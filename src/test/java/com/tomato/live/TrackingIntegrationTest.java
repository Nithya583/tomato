package com.tomato.live;

import com.tomato.live.auth.JwtService;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.order.PaymentStatus;
import com.tomato.live.restaurant.Restaurant;
import com.tomato.live.restaurant.RestaurantRepository;
import com.tomato.live.rider.Rider;
import com.tomato.live.rider.RiderGeoStore;
import com.tomato.live.rider.RiderRepository;
import com.tomato.live.tracking.TrackingEvent;
import com.tomato.live.tracking.TrackingEventBroadcaster;
import com.tomato.live.user.Role;
import com.tomato.live.user.User;
import com.tomato.live.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TrackingIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired UserRepository userRepository;
    @Autowired RestaurantRepository restaurantRepository;
    @Autowired RiderRepository riderRepository;
    @Autowired OrderRepository orderRepository;
    @Autowired JwtService jwtService;

    @MockBean RiderGeoStore riderGeoStore;
    @MockBean TrackingEventBroadcaster trackingEventBroadcaster;

    @Test
    void sseTrackingAuthorizesCustomerAndBroadcastsRealLocationAndStatusUpdates() throws Exception {
        User customer = userRepository.save(new User(null, "tc1-" + UUID.randomUUID() + "@t.com", "h", "Cust", Role.CUSTOMER));
        User stranger = userRepository.save(new User(null, "tc2-" + UUID.randomUUID() + "@t.com", "h", "Stranger", Role.CUSTOMER));
        User owner = userRepository.save(new User(null, "to-" + UUID.randomUUID() + "@t.com", "h", "Owner", Role.RESTAURANT));
        User riderUser = userRepository.save(new User(null, "tr-" + UUID.randomUUID() + "@t.com", "h", "Rider", Role.RIDER));

        Restaurant rest = restaurantRepository.save(new Restaurant(null, owner, "Saravana", "Chennai", 13.0827, 80.2707));
        Rider rider = new Rider(null, riderUser, "Rider", 2);
        rider.updateLocation(13.0827, 80.2707, Instant.now());
        rider = riderRepository.saveAndFlush(rider);

        Order order = new Order(null, customer, rest, null, 13.0418, 80.2341, "T Nagar", 18000, "INR", "[]");
        order.setPaymentStatus(PaymentStatus.SUCCEEDED);
        order.setStatus(OrderStatus.PICKED_UP);
        order.setAssignedRider(rider);
        order = orderRepository.saveAndFlush(order);

        String custToken = jwtService.generateToken(customer);
        String strangerToken = jwtService.generateToken(stranger);
        String riderToken = jwtService.generateToken(riderUser);

        // 1. Unauthenticated blocked
        mockMvc.perform(get("/api/orders/" + order.getId() + "/track"))
                .andExpect(status().isUnauthorized());

        // 2. Unauthorized customer blocked
        mockMvc.perform(get("/api/orders/" + order.getId() + "/track")
                        .header("Authorization", "Bearer " + strangerToken))
                .andExpect(status().isForbidden());

        // 3. Authorized customer opens SSE stream (works via ?token= too for EventSource!)
        MvcResult sseResult = mockMvc.perform(get("/api/orders/" + order.getId() + "/track?token=" + custToken))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andReturn();

        String initialBody = sseResult.getResponse().getContentAsString();
        assertThat(initialBody).contains("event:snapshot");
        assertThat(initialBody).contains(order.getId().toString());
        assertThat(initialBody).contains("\"rider_lat\":13.0827");
        assertThat(initialBody).contains("\"eta_seconds\":");

        // 4. Rider moves closer -> real location update broadcasts LOCATION_UPDATED with smaller ETA
        mockMvc.perform(post("/api/riders/" + rider.getId() + "/location")
                        .header("Authorization", "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"lat": 13.0500, "lng": 80.2400}
                                """))
                .andExpect(status().isOk());

        ArgumentCaptor<TrackingEvent> eventCaptor = ArgumentCaptor.forClass(TrackingEvent.class);
        verify(trackingEventBroadcaster).publish(eventCaptor.capture());

        TrackingEvent locEvent = eventCaptor.getValue();
        assertThat(locEvent.eventType()).isEqualTo("LOCATION_UPDATED");
        assertThat(locEvent.riderLat()).isEqualTo(13.0500);
        assertThat(locEvent.riderLng()).isEqualTo(80.2400);
        assertThat(locEvent.etaSeconds()).isNotNull().isPositive();

        // DB eta_seconds was also updated!
        assertThat(orderRepository.findById(order.getId()).orElseThrow().getEtaSeconds())
                .isEqualTo(locEvent.etaSeconds());

        // 5. Status change to DELIVERED broadcasts STATUS_UPDATED with eta_seconds = 0
        reset(trackingEventBroadcaster);
        mockMvc.perform(post("/api/orders/" + order.getId() + "/status")
                        .header("Authorization", "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status": "DELIVERED"}
                                """))
                .andExpect(status().isOk());

        ArgumentCaptor<TrackingEvent> statusCaptor = ArgumentCaptor.forClass(TrackingEvent.class);
        verify(trackingEventBroadcaster).publish(statusCaptor.capture());
        assertThat(statusCaptor.getValue().eventType()).isEqualTo("STATUS_UPDATED");
        assertThat(statusCaptor.getValue().status()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(statusCaptor.getValue().etaSeconds()).isEqualTo(0);
    }
}
