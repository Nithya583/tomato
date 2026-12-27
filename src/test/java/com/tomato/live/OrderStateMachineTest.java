package com.tomato.live;

import com.tomato.live.common.exception.ConflictException;
import com.tomato.live.common.exception.ForbiddenException;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderStateMachine;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.order.PaymentStatus;
import com.tomato.live.restaurant.Restaurant;
import com.tomato.live.rider.Rider;
import com.tomato.live.user.Role;
import com.tomato.live.user.User;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderStateMachineTest {

    private final OrderStateMachine stateMachine = new OrderStateMachine();

    private Order sampleOrder(OrderStatus status, PaymentStatus paymentStatus, boolean withRider) {
        User customer = new User(UUID.randomUUID(), "c@t.com", "h", "Cust", Role.CUSTOMER);
        User owner = new User(UUID.randomUUID(), "o@t.com", "h", "Owner", Role.RESTAURANT);
        Restaurant rest = new Restaurant(UUID.randomUUID(), owner, "R", "A", 13.0, 80.0);
        Order order = new Order(UUID.randomUUID(), customer, rest, null, 13.1, 80.1, "Addr", 1000, "INR", "[]");
        order.setStatus(status);
        order.setPaymentStatus(paymentStatus);
        if (withRider) {
            User ru = new User(UUID.randomUUID(), "r@t.com", "h", "Rider", Role.RIDER);
            order.setAssignedRider(new Rider(UUID.randomUUID(), ru, "Rider", 2));
        }
        return order;
    }

    @Test
    void acceptRequiresSucceededPayment() {
        Order unpaid = sampleOrder(OrderStatus.PLACED, PaymentStatus.PENDING, false);
        assertThatThrownBy(() -> stateMachine.validateTransition(unpaid, OrderStatus.ACCEPTED, Role.RESTAURANT, false, true, false))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("payment succeeds");

        Order paid = sampleOrder(OrderStatus.PLACED, PaymentStatus.SUCCEEDED, false);
        assertThatCode(() -> stateMachine.validateTransition(paid, OrderStatus.ACCEPTED, Role.RESTAURANT, false, true, false))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsIllegalTransitions() {
        Order placed = sampleOrder(OrderStatus.PLACED, PaymentStatus.SUCCEEDED, false);
        assertThatThrownBy(() -> stateMachine.validateTransition(placed, OrderStatus.READY, Role.RESTAURANT, false, true, false))
                .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> stateMachine.validateTransition(placed, OrderStatus.DELIVERED, Role.ADMIN, false, false, false))
                .isInstanceOf(ConflictException.class);

        Order delivered = sampleOrder(OrderStatus.DELIVERED, PaymentStatus.SUCCEEDED, true);
        assertThatThrownBy(() -> stateMachine.validateTransition(delivered, OrderStatus.CANCELLED, Role.ADMIN, false, false, false))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void enforcesRoleAndAssignmentRules() {
        Order readyWithoutRider = sampleOrder(OrderStatus.READY, PaymentStatus.SUCCEEDED, false);
        assertThatThrownBy(() -> stateMachine.validateTransition(readyWithoutRider, OrderStatus.PICKED_UP, Role.ADMIN, false, false, false))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("rider is assigned");

        Order readyWithRider = sampleOrder(OrderStatus.READY, PaymentStatus.SUCCEEDED, true);
        assertThatThrownBy(() -> stateMachine.validateTransition(readyWithRider, OrderStatus.PICKED_UP, Role.RESTAURANT, false, true, false))
                .isInstanceOf(ForbiddenException.class);
        assertThatCode(() -> stateMachine.validateTransition(readyWithRider, OrderStatus.PICKED_UP, Role.RIDER, false, false, true))
                .doesNotThrowAnyException();
    }

    @Test
    void enforcesCancellationRules() {
        Order placed = sampleOrder(OrderStatus.PLACED, PaymentStatus.PENDING, false);
        assertThatCode(() -> stateMachine.validateTransition(placed, OrderStatus.CANCELLED, Role.CUSTOMER, true, false, false))
                .doesNotThrowAnyException();

        Order ready = sampleOrder(OrderStatus.READY, PaymentStatus.SUCCEEDED, false);
        assertThatThrownBy(() -> stateMachine.validateTransition(ready, OrderStatus.CANCELLED, Role.CUSTOMER, true, false, false))
                .isInstanceOf(ConflictException.class);
        assertThatCode(() -> stateMachine.validateTransition(ready, OrderStatus.CANCELLED, Role.RESTAURANT, false, true, false))
                .doesNotThrowAnyException();
    }
}
