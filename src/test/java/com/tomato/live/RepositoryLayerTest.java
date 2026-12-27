package com.tomato.live;

import com.tomato.live.dispatch.DispatchOffer;
import com.tomato.live.dispatch.DispatchOfferRepository;
import com.tomato.live.dispatch.OfferStatus;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.restaurant.Restaurant;
import com.tomato.live.restaurant.RestaurantRepository;
import com.tomato.live.rider.Rider;
import com.tomato.live.rider.RiderRepository;
import com.tomato.live.rider.RiderStatus;
import com.tomato.live.user.Role;
import com.tomato.live.user.User;
import com.tomato.live.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
@ActiveProfiles("test")
class RepositoryLayerTest {

    @Autowired UserRepository userRepository;
    @Autowired RestaurantRepository restaurantRepository;
    @Autowired RiderRepository riderRepository;
    @Autowired OrderRepository orderRepository;
    @Autowired DispatchOfferRepository dispatchOfferRepository;

    @Test
    void riderCapacityAtomicIncrementEnforcesMaxCapacity() {
        User riderUser = userRepository.save(new User(null, "rider1@test.com", "hash", "Rider One", Role.RIDER));
        Rider rider = riderRepository.save(new Rider(null, riderUser, "Rider One", 2));
        rider.updateLocation(13.0827, 80.2707, Instant.now());
        riderRepository.saveAndFlush(rider);

        int first = riderRepository.incrementActiveOrderCountIfAvailable(rider.getId(), Instant.now());
        int second = riderRepository.incrementActiveOrderCountIfAvailable(rider.getId(), Instant.now());
        int third = riderRepository.incrementActiveOrderCountIfAvailable(rider.getId(), Instant.now());

        assertThat(first).isEqualTo(1);
        assertThat(second).isEqualTo(1);
        assertThat(third).isEqualTo(0); // Blocked: already at max_capacity = 2

        riderRepository.decrementActiveOrderCount(rider.getId(), Instant.now());
        int fourth = riderRepository.incrementActiveOrderCountIfAvailable(rider.getId(), Instant.now());
        assertThat(fourth).isEqualTo(1);
    }

    @Test
    void riderEntityRejectsOverCapacityIncrement() {
        User riderUser = new User(UUID.randomUUID(), "rider2@test.com", "hash", "Rider Two", Role.RIDER);
        Rider rider = new Rider(UUID.randomUUID(), riderUser, "Rider Two", 1);
        rider.updateLocation(13.08, 80.27, Instant.now());
        rider.incrementActiveOrders();

        assertThat(rider.getStatus()).isEqualTo(RiderStatus.BUSY);
        assertThatThrownBy(rider::incrementActiveOrders)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("capacity exceeded");
    }

    @Test
    void orderAndDispatchOfferQueriesWork() {
        User customer = userRepository.save(new User(null, "cust@test.com", "hash", "Cust", Role.CUSTOMER));
        User owner = userRepository.save(new User(null, "owner@test.com", "hash", "Owner", Role.RESTAURANT));
        User riderUser = userRepository.save(new User(null, "r3@test.com", "hash", "R3", Role.RIDER));

        Restaurant rest = restaurantRepository.save(new Restaurant(null, owner, "Spice Hub", "Chennai", 13.0827, 80.2707));
        Rider rider = riderRepository.save(new Rider(null, riderUser, "R3", 2));
        rider.updateLocation(13.083, 80.271, Instant.now().minusSeconds(120));
        riderRepository.saveAndFlush(rider);

        Order order = new Order(null, customer, rest, "idem-key-1", 13.09, 80.28, "Anna Nagar", 45000, "INR", "[]");
        order.setStatus(OrderStatus.READY);
        order.setReadyAt(Instant.now());
        orderRepository.saveAndFlush(order);

        assertThat(orderRepository.findByIdempotencyKey("idem-key-1")).isPresent();
        assertThat(orderRepository.findReadyUnassignedOrders()).hasSize(1);
        assertThat(riderRepository.findStaleRiders(Instant.now().minusSeconds(60))).hasSize(1);

        DispatchOffer offer = new DispatchOffer(
                order, rider, 150.0, 1,
                Instant.now().minusSeconds(40),
                Instant.now().minusSeconds(10)
        );
        dispatchOfferRepository.saveAndFlush(offer);

        assertThat(dispatchOfferRepository.findExpiredPendingOffers(Instant.now())).hasSize(1);
        assertThat(dispatchOfferRepository.findMaxAttemptNumber(order.getId())).isEqualTo(1);

        offer.setStatus(OfferStatus.EXPIRED);
        dispatchOfferRepository.saveAndFlush(offer);

        List<UUID> excluded = dispatchOfferRepository.findExcludedRiderIdsForOrderRound(order.getId(), 1);
        assertThat(excluded).containsExactly(rider.getId());
    }
}
