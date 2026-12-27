package com.tomato.live.order;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.auth.AuthenticatedUser;
import com.tomato.live.common.exception.BadRequestException;
import com.tomato.live.common.exception.ConflictException;
import com.tomato.live.common.exception.ForbiddenException;
import com.tomato.live.common.exception.ResourceNotFoundException;
import com.tomato.live.dispatch.DispatchOfferRepository;
import com.tomato.live.dispatch.OfferStatus;
import com.tomato.live.order.OrderDtos.CreateOrderRequest;
import com.tomato.live.order.OrderDtos.CreateOrderResult;
import com.tomato.live.order.OrderDtos.OrderItemDto;
import com.tomato.live.order.OrderDtos.OrderResponse;
import com.tomato.live.order.OrderDtos.OrderStatusHistoryResponse;
import com.tomato.live.order.OrderDtos.UpdateOrderStatusRequest;
import com.tomato.live.order.OrderEvents.OrderReadyEvent;
import com.tomato.live.order.OrderEvents.OrderStatusChangedEvent;
import com.tomato.live.payment.Payment;
import com.tomato.live.payment.PaymentRepository;
import com.tomato.live.restaurant.Restaurant;
import com.tomato.live.restaurant.RestaurantRepository;
import com.tomato.live.rider.RiderRepository;
import com.tomato.live.user.Role;
import com.tomato.live.user.User;
import com.tomato.live.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final OrderRepository orderRepository;
    private final OrderStatusHistoryRepository historyRepository;
    private final RestaurantRepository restaurantRepository;
    private final UserRepository userRepository;
    private final RiderRepository riderRepository;
    private final PaymentRepository paymentRepository;
    private final DispatchOfferRepository dispatchOfferRepository;
    private final OrderStateMachine stateMachine;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public OrderService(
            OrderRepository orderRepository,
            OrderStatusHistoryRepository historyRepository,
            RestaurantRepository restaurantRepository,
            UserRepository userRepository,
            RiderRepository riderRepository,
            PaymentRepository paymentRepository,
            DispatchOfferRepository dispatchOfferRepository,
            OrderStateMachine stateMachine,
            ApplicationEventPublisher eventPublisher,
            ObjectMapper objectMapper,
            TransactionTemplate transactionTemplate
    ) {
        this.orderRepository = orderRepository;
        this.historyRepository = historyRepository;
        this.restaurantRepository = restaurantRepository;
        this.userRepository = userRepository;
        this.riderRepository = riderRepository;
        this.paymentRepository = paymentRepository;
        this.dispatchOfferRepository = dispatchOfferRepository;
        this.stateMachine = stateMachine;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * Race-safe idempotent order creation.
     * If two identical requests arrive concurrently with the same Idempotency-Key,
     * PostgreSQL's UNIQUE constraint lets exactly one insert succeed; the loser
     * catches the conflict and returns the winning order cleanly.
     */
    public CreateOrderResult createOrder(
            CreateOrderRequest request,
            String idempotencyKey,
            AuthenticatedUser actor
    ) {
        if (actor.role() != Role.CUSTOMER && actor.role() != Role.ADMIN) {
            throw new ForbiddenException("FORBIDDEN", "Only CUSTOMER or ADMIN users can place orders");
        }

        String normalizedKey = normalizeIdempotencyKey(idempotencyKey);
        if (normalizedKey != null) {
            var existing = findExistingForIdempotency(normalizedKey, actor);
            if (existing != null) {
                return new CreateOrderResult(existing, true);
            }
        }

        try {
            OrderResponse created = transactionTemplate.execute(status -> createOrderTransaction(request, normalizedKey, actor));
            return new CreateOrderResult(created, false);
        } catch (DataIntegrityViolationException ex) {
            if (normalizedKey != null) {
                OrderResponse winner = findExistingForIdempotency(normalizedKey, actor);
                if (winner != null) {
                    log.info("Idempotent replay resolved after concurrent insert for key={}", normalizedKey);
                    return new CreateOrderResult(winner, true);
                }
            }
            throw ex;
        }
    }

    private OrderResponse createOrderTransaction(
            CreateOrderRequest request,
            String idempotencyKey,
            AuthenticatedUser actor
    ) {
        User customer = userRepository.findById(actor.userId())
                .orElseThrow(() -> new ResourceNotFoundException("USER_NOT_FOUND", "Customer not found"));
        Restaurant restaurant = restaurantRepository.findById(request.restaurantId())
                .orElseThrow(() -> new ResourceNotFoundException("RESTAURANT_NOT_FOUND", "Restaurant not found: " + request.restaurantId()));
        if (!restaurant.isOpen()) {
            throw new ConflictException("RESTAURANT_CLOSED", "Restaurant is currently closed");
        }

        long totalAmountCents = resolveTotalAmount(request);
        String itemsJson = serializeItems(request.items());
        String currency = (request.currency() != null && !request.currency().isBlank())
                ? request.currency().toUpperCase()
                : "INR";

        Order order = orderRepository.saveAndFlush(new Order(
                null,
                customer,
                restaurant,
                idempotencyKey,
                request.deliveryLat(),
                request.deliveryLng(),
                request.deliveryAddress(),
                totalAmountCents,
                currency,
                itemsJson
        ));

        // Create initial PENDING payment record linked to the order.
        paymentRepository.save(new Payment(order, null, totalAmountCents, currency, PaymentStatus.PENDING));

        OrderStatusHistory history = historyRepository.save(
                new OrderStatusHistory(order, null, OrderStatus.PLACED, customer, "Order placed")
        );

        log.info("Created order {} for customer {} at restaurant {} (amount={} {}, idempotencyKey={})",
                order.getId(), customer.getId(), restaurant.getId(), totalAmountCents, currency, idempotencyKey);

        return OrderResponse.from(order, List.of(OrderStatusHistoryResponse.from(history)));
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrder(UUID orderId, AuthenticatedUser actor) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found: " + orderId));

        ensureCanViewOrder(order, actor);

        List<OrderStatusHistoryResponse> history = historyRepository.findByOrderIdOrderByCreatedAtAsc(orderId)
                .stream()
                .map(OrderStatusHistoryResponse::from)
                .toList();

        return OrderResponse.from(order, history);
    }

    @Transactional(readOnly = true)
    public List<OrderResponse> listMyOrders(AuthenticatedUser actor) {
        return orderRepository.findByCustomerIdOrderByCreatedAtDesc(actor.userId()).stream()
                .map(o -> OrderResponse.from(o, null))
                .toList();
    }

    @Transactional
    public OrderResponse updateStatus(UUID orderId, UpdateOrderStatusRequest request, AuthenticatedUser actor) {
        // Lock the Order row first (consistent lock ordering: Order -> Offer -> Rider).
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found: " + orderId));

        boolean isCustomer = order.getCustomer().getId().equals(actor.userId());
        boolean isRestaurantOwner = order.getRestaurant().getOwner().getId().equals(actor.userId());
        boolean isAssignedRider = order.getAssignedRider() != null
                && order.getAssignedRider().getUser().getId().equals(actor.userId());

        OrderStatus fromStatus = order.getStatus();
        OrderStatus targetStatus = request.status();

        stateMachine.validateTransition(order, targetStatus, actor.role(), isCustomer, isRestaurantOwner, isAssignedRider);

        Instant now = Instant.now();
        order.setStatus(targetStatus);
        switch (targetStatus) {
            case ACCEPTED -> order.setAcceptedAt(now);
            case READY -> order.setReadyAt(now);
            case PICKED_UP -> order.setPickedUpAt(now);
            case DELIVERED -> {
                order.setDeliveredAt(now);
                order.setEtaSeconds(0);
                releaseAssignedRiderCapacity(order, now);
            }
            case CANCELLED -> {
                order.setCancelledAt(now);
                order.setCancellationReason(request.reason());
                releaseAssignedRiderCapacity(order, now);
                supersedePendingOfferIfAny(orderId, now);
            }
            case PLACED -> { /* unreachable */ }
        }

        orderRepository.save(order);

        User changedBy = userRepository.getReferenceById(actor.userId());
        historyRepository.save(new OrderStatusHistory(order, fromStatus, targetStatus, changedBy, request.reason()));

        // Publish Spring events; downstream listeners run AFTER_COMMIT so Redis never sees rolled-back state.
        eventPublisher.publishEvent(new OrderStatusChangedEvent(orderId, fromStatus, targetStatus, actor.userId(), request.reason(), now));
        if (targetStatus == OrderStatus.READY) {
            eventPublisher.publishEvent(new OrderReadyEvent(orderId, now));
        }

        log.info("Order {} transitioned {} -> {} by user {} ({})", orderId, fromStatus, targetStatus, actor.userId(), actor.role());

        List<OrderStatusHistoryResponse> history = historyRepository.findByOrderIdOrderByCreatedAtAsc(orderId)
                .stream()
                .map(OrderStatusHistoryResponse::from)
                .toList();

        return OrderResponse.from(order, history);
    }

    private OrderResponse findExistingForIdempotency(String idempotencyKey, AuthenticatedUser actor) {
        return transactionTemplate.execute(status -> orderRepository.findByIdempotencyKey(idempotencyKey)
                .map(order -> {
                    if (actor.role() != Role.ADMIN && !order.getCustomer().getId().equals(actor.userId())) {
                        throw new ConflictException(
                                "IDEMPOTENCY_KEY_CONFLICT",
                                "Idempotency-Key is already used by another request"
                        );
                    }
                    List<OrderStatusHistoryResponse> history = historyRepository
                            .findByOrderIdOrderByCreatedAtAsc(order.getId())
                            .stream()
                            .map(OrderStatusHistoryResponse::from)
                            .toList();
                    return OrderResponse.from(order, history);
                })
                .orElse(null));
    }

    private void ensureCanViewOrder(Order order, AuthenticatedUser actor) {
        if (actor.role() == Role.ADMIN) {
            return;
        }
        boolean isCustomer = order.getCustomer().getId().equals(actor.userId());
        boolean isRestaurantOwner = order.getRestaurant().getOwner().getId().equals(actor.userId());
        boolean isAssignedRider = order.getAssignedRider() != null
                && order.getAssignedRider().getUser().getId().equals(actor.userId());
        if (!isCustomer && !isRestaurantOwner && !isAssignedRider) {
            throw new ForbiddenException("FORBIDDEN", "You are not authorized to view this order");
        }
    }

    private void releaseAssignedRiderCapacity(Order order, Instant now) {
        if (order.getAssignedRider() != null) {
            riderRepository.decrementActiveOrderCount(order.getAssignedRider().getId(), now);
        }
    }

    private void supersedePendingOfferIfAny(UUID orderId, Instant now) {
        dispatchOfferRepository.findFirstByOrderIdAndStatus(orderId, OfferStatus.PENDING)
                .ifPresent(offer -> {
                    offer.setStatus(OfferStatus.SUPERSEDED);
                    offer.setRespondedAt(now);
                    dispatchOfferRepository.save(offer);
                });
    }

    private String normalizeIdempotencyKey(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String trimmed = key.trim();
        if (trimmed.length() > 255) {
            throw new BadRequestException("INVALID_IDEMPOTENCY_KEY", "Idempotency-Key must be 255 characters or fewer");
        }
        return trimmed;
    }

    private long resolveTotalAmount(CreateOrderRequest request) {
        if (request.totalAmountCents() != null) {
            return request.totalAmountCents();
        }
        if (request.items() == null || request.items().isEmpty()) {
            throw new BadRequestException("MISSING_TOTAL", "Provide either items or totalAmountCents");
        }
        long sum = 0;
        for (OrderItemDto item : request.items()) {
            sum = Math.addExact(sum, Math.multiplyExact(item.unitPriceCents(), item.quantity()));
        }
        return sum;
    }

    private String serializeItems(List<OrderItemDto> items) {
        if (items == null || items.isEmpty()) {
            return "[]";
        }
        try {
            return objectMapper.writeValueAsString(items);
        } catch (JsonProcessingException ex) {
            throw new BadRequestException("INVALID_ITEMS", "Unable to serialize order items");
        }
    }
}
