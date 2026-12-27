package com.tomato.live.tracking;

import com.tomato.live.auth.AuthenticatedUser;
import com.tomato.live.common.config.TomatoProperties;
import com.tomato.live.common.exception.ForbiddenException;
import com.tomato.live.common.exception.ResourceNotFoundException;
import com.tomato.live.dispatch.OrderAssignedEvent;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderEvents.OrderStatusChangedEvent;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.rider.Rider;
import com.tomato.live.rider.RiderLocationUpdatedEvent;
import com.tomato.live.tracking.EtaCalculator.EtaEstimate;
import com.tomato.live.user.Role;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class TrackingService {

    private static final Logger log = LoggerFactory.getLogger(TrackingService.class);
    private static final List<OrderStatus> ACTIVE_TRACKABLE_STATUSES = List.of(OrderStatus.READY, OrderStatus.PICKED_UP);

    private final OrderRepository orderRepository;
    private final EtaCalculator etaCalculator;
    private final SseEmitterRegistry emitterRegistry;
    private final Optional<TrackingEventBroadcaster> redisBroadcaster;
    private final TomatoProperties properties;

    public TrackingService(
            OrderRepository orderRepository,
            EtaCalculator etaCalculator,
            SseEmitterRegistry emitterRegistry,
            Optional<TrackingEventBroadcaster> redisBroadcaster,
            TomatoProperties properties
    ) {
        this.orderRepository = orderRepository;
        this.etaCalculator = etaCalculator;
        this.emitterRegistry = emitterRegistry;
        this.redisBroadcaster = redisBroadcaster;
        this.properties = properties;
    }

    /**
     * Authorizes the caller, opens an SSE stream, and immediately pushes a live snapshot
     * built from the real current PostgreSQL order & rider location.
     */
    @Transactional(readOnly = true)
    public SseEmitter openStream(UUID orderId, AuthenticatedUser actor) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found: " + orderId));
        ensureCanTrack(order, actor);

        TrackingEvent snapshot = toEvent("SNAPSHOT", order, order.getAssignedRider(), "Live tracking connected", Instant.now());
        SseEmitter emitter = emitterRegistry.register(orderId, properties.getTracking().getSseTimeoutMs());
        emitterRegistry.sendEvent(emitter, snapshot);
        return emitter;
    }

    /**
     * Reusable read-only snapshot used by both SSE initial connect and AI Support (Step 9).
     */
    @Transactional(readOnly = true)
    public TrackingEvent getCurrentSnapshot(UUID orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found: " + orderId));
        return toEvent("SNAPSHOT", order, order.getAssignedRider(), null, Instant.now());
    }

    @org.springframework.scheduling.annotation.Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onOrderStatusChanged(OrderStatusChangedEvent event) {
        Order order = orderRepository.findById(event.orderId()).orElse(null);
        if (order == null) {
            return;
        }
        EtaEstimate eta = etaCalculator.estimate(order, order.getAssignedRider());
        orderRepository.updateEtaSeconds(order.getId(), eta.etaSeconds());

        TrackingEvent payload = toEvent(
                "STATUS_UPDATED",
                order,
                order.getAssignedRider(),
                "Order status changed from " + event.fromStatus() + " to " + event.toStatus(),
                event.occurredAt()
        );
        broadcast(payload);
    }

    @org.springframework.scheduling.annotation.Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onOrderAssigned(OrderAssignedEvent event) {
        Order order = orderRepository.findById(event.orderId()).orElse(null);
        if (order == null) {
            return;
        }
        EtaEstimate eta = etaCalculator.estimate(order, order.getAssignedRider());
        orderRepository.updateEtaSeconds(order.getId(), eta.etaSeconds());

        TrackingEvent payload = toEvent(
                "RIDER_ASSIGNED",
                order,
                order.getAssignedRider(),
                "Rider assigned to order",
                event.assignedAt()
        );
        broadcast(payload);
    }

    @org.springframework.scheduling.annotation.Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onRiderLocationUpdated(RiderLocationUpdatedEvent event) {
        List<Order> activeOrders = orderRepository.findByAssignedRiderIdAndStatusIn(
                event.riderId(),
                ACTIVE_TRACKABLE_STATUSES
        );
        for (Order order : activeOrders) {
            EtaEstimate eta = etaCalculator.estimate(order, order.getAssignedRider());
            orderRepository.updateEtaSeconds(order.getId(), eta.etaSeconds());

            TrackingEvent payload = toEvent(
                    "LOCATION_UPDATED",
                    order,
                    order.getAssignedRider(),
                    "Rider location updated",
                    event.timestamp()
            );
            broadcast(payload);
        }
    }

    @Scheduled(fixedDelay = 20000)
    public void sendKeepalives() {
        emitterRegistry.sendKeepaliveComments();
    }

    private void broadcast(TrackingEvent event) {
        if (redisBroadcaster.isPresent()) {
            redisBroadcaster.get().publish(event);
        } else {
            // Test profile fallback when Redis Pub/Sub bean is disabled
            emitterRegistry.sendToOrder(event.orderId(), event);
        }
    }

    private TrackingEvent toEvent(String eventType, Order order, Rider rider, String message, Instant timestamp) {
        EtaEstimate eta = etaCalculator.estimate(order, rider);
        return new TrackingEvent(
                eventType,
                order.getId(),
                order.getStatus(),
                rider != null ? rider.getId() : null,
                rider != null ? rider.getCurrentLat() : null,
                rider != null ? rider.getCurrentLng() : null,
                eta.distanceMeters(),
                eta.etaSeconds(),
                message,
                timestamp
        );
    }

    private void ensureCanTrack(Order order, AuthenticatedUser actor) {
        if (actor.role() == Role.ADMIN) {
            return;
        }
        boolean isCustomer = order.getCustomer().getId().equals(actor.userId());
        boolean isRestaurantOwner = order.getRestaurant().getOwner().getId().equals(actor.userId());
        boolean isAssignedRider = order.getAssignedRider() != null
                && order.getAssignedRider().getUser().getId().equals(actor.userId());
        if (!isCustomer && !isRestaurantOwner && !isAssignedRider) {
            throw new ForbiddenException("FORBIDDEN", "You are not authorized to track this order");
        }
    }
}
