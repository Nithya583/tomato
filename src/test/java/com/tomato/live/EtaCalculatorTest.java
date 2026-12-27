package com.tomato.live;

import com.tomato.live.common.config.TomatoProperties;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.restaurant.Restaurant;
import com.tomato.live.rider.Rider;
import com.tomato.live.tracking.EtaCalculator;
import com.tomato.live.tracking.EtaCalculator.EtaEstimate;
import com.tomato.live.user.Role;
import com.tomato.live.user.User;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class EtaCalculatorTest {

    private final EtaCalculator calculator = new EtaCalculator(new TomatoProperties());

    private Order sampleOrder(OrderStatus status) {
        User c = new User(UUID.randomUUID(), "c@t.com", "h", "C", Role.CUSTOMER);
        User o = new User(UUID.randomUUID(), "o@t.com", "h", "O", Role.RESTAURANT);
        Restaurant r = new Restaurant(UUID.randomUUID(), o, "R", "A", 13.0827, 80.2707);
        Order order = new Order(UUID.randomUUID(), c, r, null, 13.0418, 80.2341, "T Nagar", 1000, "INR", "[]");
        order.setStatus(status);
        return order;
    }

    @Test
    void haversineMatchesKnownChennaiDistance() {
        double dist = calculator.distanceMeters(13.0827, 80.2707, 13.0418, 80.2341);
        assertThat(dist).isBetween(5500.0, 6500.0);
    }

    @Test
    void etaUsesBothLegsBeforePickupAndSingleLegAfterPickup() {
        User ru = new User(UUID.randomUUID(), "r@t.com", "h", "R", Role.RIDER);
        Rider rider = new Rider(UUID.randomUUID(), ru, "R", 2);
        rider.updateLocation(13.1000, 80.2707, Instant.now());

        EtaEstimate beforePickup = calculator.estimate(sampleOrder(OrderStatus.READY), rider);
        EtaEstimate afterPickup = calculator.estimate(sampleOrder(OrderStatus.PICKED_UP), rider);

        assertThat(beforePickup.etaSeconds()).isNotNull();
        assertThat(afterPickup.etaSeconds()).isNotNull();
        assertThat(beforePickup.distanceMeters()).isGreaterThan(afterPickup.distanceMeters());
    }

    @Test
    void deliveredIsZeroAndMissingLocationOrCancelledIsNull() {
        User ru = new User(UUID.randomUUID(), "r@t.com", "h", "R", Role.RIDER);
        Rider noLocationRider = new Rider(UUID.randomUUID(), ru, "R", 2);

        assertThat(calculator.estimate(sampleOrder(OrderStatus.DELIVERED), noLocationRider))
                .isEqualTo(new EtaEstimate(0.0, 0));
        assertThat(calculator.estimate(sampleOrder(OrderStatus.CANCELLED), noLocationRider))
                .isEqualTo(new EtaEstimate(null, null));
        assertThat(calculator.estimate(sampleOrder(OrderStatus.PICKED_UP), noLocationRider))
                .isEqualTo(new EtaEstimate(null, null));
    }
}
