package com.tomato.live;

import com.tomato.live.auth.JwtService;
import com.tomato.live.dispatch.DispatchOffer;
import com.tomato.live.dispatch.DispatchOfferRepository;
import com.tomato.live.dispatch.OfferStatus;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.restaurant.Restaurant;
import com.tomato.live.restaurant.RestaurantRepository;
import com.tomato.live.rider.NearbyRider;
import com.tomato.live.rider.Rider;
import com.tomato.live.rider.RiderGeoStore;
import com.tomato.live.rider.RiderRepository;
import com.tomato.live.rider.RiderService;
import com.tomato.live.rider.RiderStatus;
import com.tomato.live.user.Role;
import com.tomato.live.user.User;
import com.tomato.live.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RiderLocationIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired UserRepository userRepository;
    @Autowired RiderRepository riderRepository;
    @Autowired RestaurantRepository restaurantRepository;
    @Autowired OrderRepository orderRepository;
    @Autowired DispatchOfferRepository dispatchOfferRepository;
    @Autowired RiderService riderService;
    @Autowired JwtService jwtService;

    @MockBean RiderGeoStore riderGeoStore;

    private Rider createRider(String prefix, int capacity) {
        User u = userRepository.save(new User(null, prefix + "-" + UUID.randomUUID() + "@t.com", "h", prefix, Role.RIDER));
        return riderRepository.saveAndFlush(new Rider(null, u, prefix, capacity));
    }

    @Test
    void locationUpdateMarksOnlineIndexesRedisAndEnforcesOwnership() throws Exception {
        User u1 = userRepository.save(new User(null, "ru1-" + UUID.randomUUID() + "@t.com", "h", "R1", Role.RIDER));
        Rider r1 = riderRepository.saveAndFlush(new Rider(null, u1, "R1", 2));
        User u2 = userRepository.save(new User(null, "ru2-" + UUID.randomUUID() + "@t.com", "h", "R2", Role.RIDER));

        String token1 = jwtService.generateToken(u1);
        String token2 = jwtService.generateToken(u2);

        // Rider updates own location -> 200 OK + Redis GEO indexed
        mockMvc.perform(post("/api/riders/" + r1.getId() + "/location")
                        .header("Authorization", "Bearer " + token1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"lat": 13.0827, "lng": 80.2707}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ONLINE"))
                .andExpect(jsonPath("$.indexed_in_geo").value(true));

        verify(riderGeoStore).recordLocation(eq(r1.getId()), eq(13.0827), eq(80.2707), any(Instant.class));

        // Another rider cannot hijack r1's location
        mockMvc.perform(post("/api/riders/" + r1.getId() + "/location")
                        .header("Authorization", "Bearer " + token2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"lat": 13.08, "lng": 80.27}
                                """))
                .andExpect(status().isForbidden());

        // Invalid coordinates rejected
        mockMvc.perform(post("/api/riders/" + r1.getId() + "/location")
                        .header("Authorization", "Bearer " + token1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"lat": 199.0, "lng": 80.27}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void staleRiderAutoOfflineAndEligibleNearestFilteringWork() {
        Rider stale = createRider("stale", 2);
        stale.updateLocation(13.08, 80.27, Instant.now().minusSeconds(120));
        riderRepository.saveAndFlush(stale);

        Rider full = createRider("full", 1);
        full.updateLocation(13.081, 80.271, Instant.now());
        full.incrementActiveOrders();
        riderRepository.saveAndFlush(full);

        Rider excluded = createRider("excluded", 2);
        excluded.updateLocation(13.082, 80.272, Instant.now());
        riderRepository.saveAndFlush(excluded);

        Rider eligible = createRider("eligible", 2);
        eligible.updateLocation(13.085, 80.275, Instant.now());
        riderRepository.saveAndFlush(eligible);

        when(riderGeoStore.findStaleRiderIds(any(Instant.class))).thenReturn(List.of(stale.getId()));
        int markedOffline = riderService.markStaleRidersOffline();
        assertThat(markedOffline).isGreaterThanOrEqualTo(1);
        assertThat(riderRepository.findById(stale.getId()).orElseThrow().getStatus()).isEqualTo(RiderStatus.OFFLINE);
        verify(riderGeoStore).removeRider(stale.getId());

        when(riderGeoStore.findNearestRiders(anyDouble(), anyDouble(), anyDouble(), anyInt()))
                .thenReturn(List.of(
                        new NearbyRider(stale.getId(), 100.0),
                        new NearbyRider(full.getId(), 200.0),
                        new NearbyRider(excluded.getId(), 300.0),
                        new NearbyRider(eligible.getId(), 500.0)
                ));

        List<NearbyRider> picked = riderService.findNearestEligibleRiders(13.08, 80.27, 5.0, 5, Set.of(excluded.getId()));
        assertThat(picked).extracting(NearbyRider::riderId).containsExactly(eligible.getId());
    }

    @Test
    void getOffersFiltersByStatusAndEnforcesOwnership() throws Exception {
        User u1 = userRepository.save(new User(null, "ro1-" + UUID.randomUUID() + "@t.com", "h", "RO1", Role.RIDER));
        Rider r1 = riderRepository.saveAndFlush(new Rider(null, u1, "RO1", 2));
        User cust = userRepository.save(new User(null, "roc-" + UUID.randomUUID() + "@t.com", "h", "C", Role.CUSTOMER));
        User owner = userRepository.save(new User(null, "roo-" + UUID.randomUUID() + "@t.com", "h", "O", Role.RESTAURANT));
        Restaurant rest = restaurantRepository.save(new Restaurant(null, owner, "Cafe", "Chennai", 13.08, 80.27));
        Order order = orderRepository.saveAndFlush(new Order(null, cust, rest, null, 13.09, 80.28, "Addr", 12000, "INR", "[]"));

        DispatchOffer pending = new DispatchOffer(order, r1, 400.0, 1, Instant.now(), Instant.now().plusSeconds(30));
        dispatchOfferRepository.saveAndFlush(pending);

        String riderToken = jwtService.generateToken(u1);
        String custToken = jwtService.generateToken(cust);

        mockMvc.perform(get("/api/riders/" + r1.getId() + "/offers?status=PENDING")
                        .header("Authorization", "Bearer " + riderToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].status").value("PENDING"))
                .andExpect(jsonPath("$[0].restaurant_name").value("Cafe"));

        mockMvc.perform(get("/api/riders/" + r1.getId() + "/offers")
                        .header("Authorization", "Bearer " + custToken))
                .andExpect(status().isForbidden());
    }
}
