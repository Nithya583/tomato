package com.tomato.live.support;

import com.tomato.live.auth.AuthenticatedUser;
import com.tomato.live.common.exception.ForbiddenException;
import com.tomato.live.common.exception.ResourceNotFoundException;
import com.tomato.live.dispatch.DispatchOffer;
import com.tomato.live.dispatch.DispatchOfferRepository;
import com.tomato.live.dispatch.OfferStatus;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.payment.Payment;
import com.tomato.live.payment.PaymentRepository;
import com.tomato.live.rider.Rider;
import com.tomato.live.support.DelayClassifier.DelayClassification;
import com.tomato.live.support.SupportDtos.OrderFactsSnapshot;
import com.tomato.live.tracking.EtaCalculator;
import com.tomato.live.tracking.EtaCalculator.EtaEstimate;
import com.tomato.live.user.Role;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Backend data-retrieval tools called by AI Customer Support so every answer is
 * grounded strictly in live PostgreSQL records and computed Haversine ETA.
 */
@Component
public class OrderSupportTools {

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final DispatchOfferRepository offerRepository;
    private final EtaCalculator etaCalculator;
    private final DelayClassifier delayClassifier;

    public OrderSupportTools(
            OrderRepository orderRepository,
            PaymentRepository paymentRepository,
            DispatchOfferRepository offerRepository,
            EtaCalculator etaCalculator,
            DelayClassifier delayClassifier
    ) {
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.offerRepository = offerRepository;
        this.etaCalculator = etaCalculator;
        this.delayClassifier = delayClassifier;
    }

    @Transactional(readOnly = true)
    public Optional<UUID> findLatestOrderIdForCustomer(UUID customerId) {
        List<Order> orders = orderRepository.findByCustomerIdOrderByCreatedAtDesc(customerId);
        return orders.isEmpty() ? Optional.empty() : Optional.of(orders.get(0).getId());
    }

    @Transactional(readOnly = true)
    public OrderFactsSnapshot fetchOrderFacts(UUID orderId, AuthenticatedUser actor) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found: " + orderId));

        ensureAuthorized(order, actor);

        Rider rider = order.getAssignedRider();
        EtaEstimate eta = etaCalculator.estimate(order, rider);

        List<DispatchOffer> offers = offerRepository.findByOrderIdOrderByOfferedAtDesc(orderId);
        int expiredCount = (int) offers.stream().filter(o -> o.getStatus() == OfferStatus.EXPIRED).count();
        int pendingCount = (int) offers.stream().filter(o -> o.getStatus() == OfferStatus.PENDING).count();

        String lastPaymentFailure = paymentRepository.findTopByOrderIdOrderByCreatedAtDesc(orderId)
                .map(Payment::getFailureReason)
                .orElse(null);

        DelayClassification delay = delayClassifier.classify(order, expiredCount, lastPaymentFailure, Instant.now());

        return new OrderFactsSnapshot(
                order.getId(),
                order.getStatus(),
                order.getPaymentStatus(),
                order.getRestaurant().getName(),
                rider != null ? rider.getId() : null,
                rider != null ? rider.getName() : null,
                rider != null ? rider.getStatus() : null,
                rider != null ? rider.getCurrentLat() : null,
                rider != null ? rider.getCurrentLng() : null,
                rider != null ? rider.getLastLocationAt() : null,
                eta.distanceMeters(),
                eta.etaSeconds(),
                order.getCreatedAt(),
                order.getAcceptedAt(),
                order.getReadyAt(),
                order.getPickedUpAt(),
                order.getDeliveredAt(),
                order.getCancelledAt(),
                order.getCancellationReason(),
                lastPaymentFailure,
                offers.size(),
                expiredCount,
                pendingCount,
                delay.category(),
                delay.explanation()
        );
    }

    public void ensureAuthorized(Order order, AuthenticatedUser actor) {
        if (actor.role() == Role.ADMIN) {
            return;
        }
        boolean isCustomer = order.getCustomer().getId().equals(actor.userId());
        boolean isRestaurantOwner = order.getRestaurant().getOwner().getId().equals(actor.userId());
        boolean isAssignedRider = order.getAssignedRider() != null
                && order.getAssignedRider().getUser().getId().equals(actor.userId());
        if (!isCustomer && !isRestaurantOwner && !isAssignedRider) {
            throw new ForbiddenException("FORBIDDEN", "You are not authorized to ask support about this order");
        }
    }
}
