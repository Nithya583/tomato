package com.tomato.live.order;

import com.tomato.live.common.exception.ConflictException;
import com.tomato.live.common.exception.ForbiddenException;
import com.tomato.live.user.Role;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Explicit, single-source-of-truth finite state machine for the order lifecycle:
 *
 *   PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED
 *
 * Cancellation is allowed from PLACED/ACCEPTED (customer, restaurant, admin)
 * and READY (restaurant, admin), never after PICKED_UP or DELIVERED.
 */
@Component
public class OrderStateMachine {

    private static final Map<OrderStatus, Set<OrderStatus>> ALLOWED_TRANSITIONS = new EnumMap<>(OrderStatus.class);

    static {
        ALLOWED_TRANSITIONS.put(OrderStatus.PLACED, EnumSet.of(OrderStatus.ACCEPTED, OrderStatus.CANCELLED));
        ALLOWED_TRANSITIONS.put(OrderStatus.ACCEPTED, EnumSet.of(OrderStatus.READY, OrderStatus.CANCELLED));
        ALLOWED_TRANSITIONS.put(OrderStatus.READY, EnumSet.of(OrderStatus.PICKED_UP, OrderStatus.CANCELLED));
        ALLOWED_TRANSITIONS.put(OrderStatus.PICKED_UP, EnumSet.of(OrderStatus.DELIVERED));
        ALLOWED_TRANSITIONS.put(OrderStatus.DELIVERED, EnumSet.noneOf(OrderStatus.class));
        ALLOWED_TRANSITIONS.put(OrderStatus.CANCELLED, EnumSet.noneOf(OrderStatus.class));
    }

    public void validateTransition(
            Order order,
            OrderStatus targetStatus,
            Role actorRole,
            boolean isOrderCustomer,
            boolean isRestaurantOwner,
            boolean isAssignedRider
    ) {
        OrderStatus current = order.getStatus();

        if (!ALLOWED_TRANSITIONS.getOrDefault(current, Set.of()).contains(targetStatus)) {
            throw new ConflictException(
                    "INVALID_STATE_TRANSITION",
                    "Cannot transition order from " + current + " to " + targetStatus
            );
        }

        // Authorization rules per target state
        switch (targetStatus) {
            case ACCEPTED -> {
                if (actorRole != Role.ADMIN && !isRestaurantOwner) {
                    throw new ForbiddenException("FORBIDDEN", "Only the restaurant owner or ADMIN can accept an order");
                }
                // Payment gating: an order MUST NOT be accepted until payment succeeds.
                if (order.getPaymentStatus() != PaymentStatus.SUCCEEDED) {
                    throw new ConflictException(
                            "PAYMENT_REQUIRED",
                            "Order cannot be accepted until payment succeeds (current payment status: "
                                    + order.getPaymentStatus() + ")"
                    );
                }
            }
            case READY -> {
                if (actorRole != Role.ADMIN && !isRestaurantOwner) {
                    throw new ForbiddenException("FORBIDDEN", "Only the restaurant owner or ADMIN can mark an order READY");
                }
            }
            case PICKED_UP -> {
                if (actorRole != Role.ADMIN && !isAssignedRider) {
                    throw new ForbiddenException("FORBIDDEN", "Only the assigned rider or ADMIN can mark an order PICKED_UP");
                }
                if (order.getAssignedRider() == null) {
                    throw new ConflictException("RIDER_NOT_ASSIGNED", "Cannot mark order PICKED_UP before a rider is assigned");
                }
            }
            case DELIVERED -> {
                if (actorRole != Role.ADMIN && !isAssignedRider) {
                    throw new ForbiddenException("FORBIDDEN", "Only the assigned rider or ADMIN can mark an order DELIVERED");
                }
            }
            case CANCELLED -> {
                if (actorRole == Role.ADMIN || isRestaurantOwner) {
                    // Allowed in PLACED, ACCEPTED, READY (already checked by ALLOWED_TRANSITIONS)
                    return;
                }
                if (isOrderCustomer && (current == OrderStatus.PLACED || current == OrderStatus.ACCEPTED)) {
                    return;
                }
                if (isOrderCustomer) {
                    throw new ConflictException(
                            "CANCELLATION_NOT_ALLOWED",
                            "Customers can only cancel orders before they are READY for pickup"
                    );
                }
                throw new ForbiddenException("FORBIDDEN", "You do not have permission to cancel this order");
            }
            case PLACED -> throw new ConflictException("INVALID_STATE_TRANSITION", "Cannot transition back to PLACED");
        }
    }

    public Set<OrderStatus> allowedNextStates(OrderStatus current) {
        return ALLOWED_TRANSITIONS.getOrDefault(current, Set.of());
    }
}
