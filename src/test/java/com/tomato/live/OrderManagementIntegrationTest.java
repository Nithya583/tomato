package com.tomato.live;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.auth.JwtService;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.PaymentStatus;
import com.tomato.live.restaurant.Restaurant;
import com.tomato.live.restaurant.RestaurantRepository;
import com.tomato.live.rider.Rider;
import com.tomato.live.rider.RiderRepository;
import com.tomato.live.user.Role;
import com.tomato.live.user.User;
import com.tomato.live.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OrderManagementIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired UserRepository userRepository;
    @Autowired RestaurantRepository restaurantRepository;
    @Autowired RiderRepository riderRepository;
    @Autowired OrderRepository orderRepository;
    @Autowired JwtService jwtService;

    @Test
    void idempotencyKeyPreventsDuplicateOrdersAndIsolatesUsers() throws Exception {
        User customer1 = userRepository.save(new User(null, "oc1-" + UUID.randomUUID() + "@t.com", "h", "C1", Role.CUSTOMER));
        User customer2 = userRepository.save(new User(null, "oc2-" + UUID.randomUUID() + "@t.com", "h", "C2", Role.CUSTOMER));
        User owner = userRepository.save(new User(null, "oo-" + UUID.randomUUID() + "@t.com", "h", "O", Role.RESTAURANT));
        Restaurant rest = restaurantRepository.save(new Restaurant(null, owner, "Dosa Express", "Chennai", 13.08, 80.27));

        String token1 = jwtService.generateToken(customer1);
        String token2 = jwtService.generateToken(customer2);
        String idemKey = "idem-" + UUID.randomUUID();
        String body = """
                {
                  "restaurantId": "%s",
                  "deliveryLat": 13.09,
                  "deliveryLng": 80.28,
                  "deliveryAddress": "Kilpauk",
                  "items": [{"name": "Masala Dosa", "quantity": 2, "unitPriceCents": 12000}],
                  "currency": "INR"
                }
                """.formatted(rest.getId());

        MvcResult first = mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + token1)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PLACED"))
                .andExpect(jsonPath("$.totalAmountCents").value(24000))
                .andReturn();

        String firstOrderId = objectMapper.readTree(first.getResponse().getContentAsString()).get("id").asText();

        // Retry with same Idempotency-Key returns the exact same order
        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + token1)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.id").value(firstOrderId));

        // Different customer trying same Idempotency-Key gets 409 Conflict
        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + token2)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_CONFLICT"));

        // Different customer cannot read customer1's order
        mockMvc.perform(get("/api/orders/" + firstOrderId)
                        .header("Authorization", "Bearer " + token2))
                .andExpect(status().isForbidden());
    }

    @Test
    void paymentGatingAndFullOrderLifecycleWork() throws Exception {
        User customer = userRepository.save(new User(null, "lc-" + UUID.randomUUID() + "@t.com", "h", "Cust", Role.CUSTOMER));
        User owner = userRepository.save(new User(null, "lo-" + UUID.randomUUID() + "@t.com", "h", "Owner", Role.RESTAURANT));
        User riderUser = userRepository.save(new User(null, "lr-" + UUID.randomUUID() + "@t.com", "h", "Rider", Role.RIDER));
        Restaurant rest = restaurantRepository.save(new Restaurant(null, owner, "Biryani Co", "Chennai", 13.08, 80.27));
        Rider rider = riderRepository.save(new Rider(null, riderUser, "Rider", 2));

        String custToken = jwtService.generateToken(customer);
        String ownerToken = jwtService.generateToken(owner);
        String riderToken = jwtService.generateToken(riderUser);

        MvcResult created = mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "restaurantId": "%s",
                                  "deliveryLat": 13.09,
                                  "deliveryLng": 80.28,
                                  "totalAmountCents": 35000
                                }
                                """.formatted(rest.getId())))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode orderNode = objectMapper.readTree(created.getResponse().getContentAsString());
        UUID orderId = UUID.fromString(orderNode.get("id").asText());

        // Cannot ACCEPT before payment succeeds
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status": "ACCEPTED"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_REQUIRED"));

        // Illegal jump PLACED -> READY blocked
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status": "READY"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE_TRANSITION"));

        // Simulate succeeded payment (Step 5 will drive this via HMAC webhook)
        Order order = orderRepository.findById(orderId).orElseThrow();
        order.setPaymentStatus(PaymentStatus.SUCCEEDED);
        orderRepository.saveAndFlush(order);

        // PLACED -> ACCEPTED -> READY
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status": "ACCEPTED"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status": "READY"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"));

        // Simulate rider assignment (Step 7 will drive this via async dispatch)
        order = orderRepository.findById(orderId).orElseThrow();
        order.setAssignedRider(rider);
        orderRepository.saveAndFlush(order);
        rider.incrementActiveOrders();
        riderRepository.saveAndFlush(rider);

        // READY -> PICKED_UP -> DELIVERED
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status": "PICKED_UP"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PICKED_UP"));

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status": "DELIVERED"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DELIVERED"))
                .andExpect(jsonPath("$.etaSeconds").value(0))
                .andExpect(jsonPath("$.history.length()").value(5));

        // Rider capacity must be released back to 0 after delivery
        Rider reloadedRider = riderRepository.findById(rider.getId()).orElseThrow();
        assertThat(reloadedRider.getActiveOrderCount()).isEqualTo(0);
    }
}
