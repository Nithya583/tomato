package com.tomato.live;

import com.tomato.live.auth.AuthenticatedUser;
import com.tomato.live.auth.JwtService;
import com.tomato.live.common.exception.ApiException;
import com.tomato.live.dispatch.DispatchDtos.AcceptOfferResponse;
import com.tomato.live.dispatch.DispatchDtos.DispatchOutcome;
import com.tomato.live.dispatch.DispatchDtos.DispatchResult;
import com.tomato.live.dispatch.DispatchJob;
import com.tomato.live.dispatch.DispatchOffer;
import com.tomato.live.dispatch.DispatchOfferRepository;
import com.tomato.live.dispatch.DispatchQueueStore;
import com.tomato.live.dispatch.DispatchService;
import com.tomato.live.dispatch.OfferStatus;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.order.PaymentStatus;
import com.tomato.live.restaurant.Restaurant;
import com.tomato.live.restaurant.RestaurantRepository;
import com.tomato.live.rider.NearbyRider;
import com.tomato.live.rider.Rider;
import com.tomato.live.rider.RiderGeoStore;
import com.tomato.live.rider.RiderRepository;
import com.tomato.live.rider.RiderStatus;
import com.tomato.live.user.Role;
import com.tomato.live.user.User;
import com.tomato.live.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DispatchConcurrencyIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired DispatchService dispatchService;
    @Autowired DispatchOfferRepository offerRepository;
    @Autowired OrderRepository orderRepository;
    @Autowired RiderRepository riderRepository;
    @Autowired RestaurantRepository restaurantRepository;
    @Autowired UserRepository userRepository;
    @Autowired JwtService jwtService;

    @MockBean RiderGeoStore riderGeoStore;
    @MockBean DispatchQueueStore dispatchQueueStore;

    private record Fixture(Order order, User riderUser, Rider rider) {}

    private Rider createOnlineRider(String prefix, int capacity) {
        User u = userRepository.save(new User(null, prefix + "-" + UUID.randomUUID() + "@t.com", "h", prefix, Role.RIDER));
        Rider r = new Rider(null, u, prefix, capacity);
        r.updateLocation(13.083, 80.271, Instant.now());
        return riderRepository.saveAndFlush(r);
    }

    private Order createReadyOrder() {
        User cust = userRepository.save(new User(null, "dc-" + UUID.randomUUID() + "@t.com", "h", "C", Role.CUSTOMER));
        User owner = userRepository.save(new User(null, "do-" + UUID.randomUUID() + "@t.com", "h", "O", Role.RESTAURANT));
        Restaurant rest = restaurantRepository.save(new Restaurant(null, owner, "Fast Wok", "Chennai", 13.0827, 80.2707));
        Order o = new Order(null, cust, rest, null, 13.09, 80.28, "Addr", 20000, "INR", "[]");
        o.setPaymentStatus(PaymentStatus.SUCCEEDED);
        o.setStatus(OrderStatus.READY);
        o.setReadyAt(Instant.now());
        return orderRepository.saveAndFlush(o);
    }

    @Test
    void simultaneousDispatchCreatesExactlyOnePendingOffer() throws Exception {
        Order order = createReadyOrder();
        Rider rider = createOnlineRider("disp-r", 2);

        when(riderGeoStore.findNearestRiders(anyDouble(), anyDouble(), anyDouble(), anyInt()))
                .thenReturn(List.of(new NearbyRider(rider.getId(), 250.0)));

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger createdCount = new AtomicInteger();

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    go.await();
                    DispatchResult res = dispatchService.dispatchOrder(order.getId(), 1);
                    if (res.outcome() == DispatchOutcome.OFFER_CREATED) {
                        createdCount.incrementAndGet();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
        }

        ready.await();
        go.countDown();
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdown();

        assertThat(createdCount.get()).isEqualTo(1);
        assertThat(offerRepository.countByOrderIdAndStatus(order.getId(), OfferStatus.PENDING)).isEqualTo(1);
    }

    @Test
    void simultaneousAcceptAllowsOnlyOneWinner() throws Exception {
        Order order = createReadyOrder();
        User riderUser = userRepository.save(new User(null, "win-" + UUID.randomUUID() + "@t.com", "h", "Win", Role.RIDER));
        Rider rider = new Rider(null, riderUser, "Win", 2);
        rider.updateLocation(13.083, 80.271, Instant.now());
        rider = riderRepository.saveAndFlush(rider);

        DispatchOffer offer = offerRepository.saveAndFlush(new DispatchOffer(
                order, rider, 150.0, 1, Instant.now(), Instant.now().plusSeconds(30)
        ));
        AuthenticatedUser actor = new AuthenticatedUser(riderUser.getId(), riderUser.getEmail(), Role.RIDER);
        final UUID riderId = rider.getId();
        final UUID offerId = offer.getId();

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger wins = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    go.await();
                    AcceptOfferResponse resp = dispatchService.acceptOffer(riderId, offerId, actor);
                    if (resp.offerStatus() == OfferStatus.ACCEPTED) {
                        wins.incrementAndGet();
                    }
                } catch (ApiException ex) {
                    conflicts.incrementAndGet();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
        }

        ready.await();
        go.countDown();
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdown();

        assertThat(wins.get()).isEqualTo(1);
        assertThat(conflicts.get()).isEqualTo(threads - 1);
        assertThat(riderRepository.findById(riderId).orElseThrow().getActiveOrderCount()).isEqualTo(1);
    }

    @Test
    void concurrentAcceptsNeverExceedRiderCapacity() throws Exception {
        User riderUser = userRepository.save(new User(null, "cap-" + UUID.randomUUID() + "@t.com", "h", "Cap", Role.RIDER));
        Rider rider = new Rider(null, riderUser, "Cap", 2); // max_capacity = 2
        rider.updateLocation(13.083, 80.271, Instant.now());
        rider = riderRepository.saveAndFlush(rider);
        AuthenticatedUser actor = new AuthenticatedUser(riderUser.getId(), riderUser.getEmail(), Role.RIDER);

        List<DispatchOffer> offers = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            Order o = createReadyOrder();
            offers.add(offerRepository.saveAndFlush(new DispatchOffer(
                    o, rider, 100.0 + i, 1, Instant.now(), Instant.now().plusSeconds(30)
            )));
        }

        final UUID riderId = rider.getId();
        ExecutorService pool = Executors.newFixedThreadPool(offers.size());
        CountDownLatch ready = new CountDownLatch(offers.size());
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger accepted = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();

        List<Future<?>> futures = new ArrayList<>();
        for (DispatchOffer off : offers) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    go.await();
                    dispatchService.acceptOffer(riderId, off.getId(), actor);
                    accepted.incrementAndGet();
                } catch (ApiException ex) {
                    rejected.incrementAndGet();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
        }

        ready.await();
        go.countDown();
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdown();

        assertThat(accepted.get()).isEqualTo(2);
        assertThat(rejected.get()).isEqualTo(3);

        Rider reloaded = riderRepository.findById(riderId).orElseThrow();
        assertThat(reloaded.getActiveOrderCount()).isEqualTo(2);
        assertThat(reloaded.getStatus()).isEqualTo(RiderStatus.BUSY);
    }

    @Test
    void lateAcceptanceAfterExpirationReturns410CommitsExpiredAndReenqueues() throws Exception {
        Order order = createReadyOrder();
        User riderUser = userRepository.save(new User(null, "late-" + UUID.randomUUID() + "@t.com", "h", "Late", Role.RIDER));
        Rider rider = new Rider(null, riderUser, "Late", 2);
        rider.updateLocation(13.083, 80.271, Instant.now());
        rider = riderRepository.saveAndFlush(rider);

        // Offer already expired 5 seconds ago
        DispatchOffer expiredOffer = offerRepository.saveAndFlush(new DispatchOffer(
                order, rider, 120.0, 1, Instant.now().minusSeconds(35), Instant.now().minusSeconds(5)
        ));

        String token = jwtService.generateToken(riderUser);
        mockMvc.perform(post("/api/riders/" + rider.getId() + "/offers/" + expiredOffer.getId() + "/accept")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("OFFER_EXPIRED"));

        // Must be committed as EXPIRED (NOT rolled back!)
        DispatchOffer reloadedOffer = offerRepository.findById(expiredOffer.getId()).orElseThrow();
        assertThat(reloadedOffer.getStatus()).isEqualTo(OfferStatus.EXPIRED);
        assertThat(riderRepository.findById(rider.getId()).orElseThrow().getActiveOrderCount()).isZero();
        verify(dispatchQueueStore, atLeastOnce()).enqueue(any(DispatchJob.class));
    }

    @Test
    void expiredOfferMovesOnToNextNearestEligibleRider() {
        Order order = createReadyOrder();
        Rider riderA = createOnlineRider("nearest-a", 2);
        Rider riderB = createOnlineRider("next-b", 2);

        when(riderGeoStore.findNearestRiders(anyDouble(), anyDouble(), anyDouble(), anyInt()))
                .thenReturn(List.of(
                        new NearbyRider(riderA.getId(), 100.0),
                        new NearbyRider(riderB.getId(), 300.0)
                ));

        // 1. First dispatch picks Rider A (nearest)
        DispatchResult first = dispatchService.dispatchOrder(order.getId(), 1);
        assertThat(first.outcome()).isEqualTo(DispatchOutcome.OFFER_CREATED);
        assertThat(first.riderId()).isEqualTo(riderA.getId());

        // 2. Simulate Rider A's offer expiring (via a backdated offer check)
        DispatchOffer offerA = offerRepository.findById(first.offerId()).orElseThrow();
        // Create replacement expired scenario using a separate order or updating expiresAt via direct expired offer
        offerRepository.delete(offerA);
        offerRepository.flush();
        DispatchOffer alreadyExpiredA = offerRepository.saveAndFlush(new DispatchOffer(
                order, riderA, 100.0, 1, Instant.now().minusSeconds(40), Instant.now().minusSeconds(5)
        ));

        int expired = dispatchService.expireDueOffers();
        assertThat(expired).isGreaterThanOrEqualTo(1);
        assertThat(offerRepository.findById(alreadyExpiredA.getId()).orElseThrow().getStatus()).isEqualTo(OfferStatus.EXPIRED);

        // 3. Next dispatch skips Rider A and offers to Rider B!
        DispatchResult second = dispatchService.dispatchOrder(order.getId(), 1);
        assertThat(second.outcome()).isEqualTo(DispatchOutcome.OFFER_CREATED);
        assertThat(second.riderId()).isEqualTo(riderB.getId());
    }
}
