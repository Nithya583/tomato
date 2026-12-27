package com.tomato.live;

import com.tomato.live.auth.JwtService;
import com.tomato.live.dispatch.DispatchOffer;
import com.tomato.live.dispatch.DispatchOfferRepository;
import com.tomato.live.dispatch.OfferStatus;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.order.PaymentStatus;
import com.tomato.live.payment.Payment;
import com.tomato.live.payment.PaymentRepository;
import com.tomato.live.restaurant.Restaurant;
import com.tomato.live.restaurant.RestaurantRepository;
import com.tomato.live.rider.Rider;
import com.tomato.live.rider.RiderRepository;
import com.tomato.live.support.SupportInteractionRepository;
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

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SupportIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired UserRepository userRepository;
    @Autowired RestaurantRepository restaurantRepository;
    @Autowired RiderRepository riderRepository;
    @Autowired OrderRepository orderRepository;
    @Autowired PaymentRepository paymentRepository;
    @Autowired DispatchOfferRepository offerRepository;
    @Autowired SupportInteractionRepository interactionRepository;
    @Autowired JwtService jwtService;

    private record BaseActors(User customer, User stranger, User owner, Restaurant restaurant) {}

    private BaseActors seedActors() {
        User customer = userRepository.save(new User(null, "sc1-" + UUID.randomUUID() + "@t.com", "h", "Cust", Role.CUSTOMER));
        User stranger = userRepository.save(new User(null, "sc2-" + UUID.randomUUID() + "@t.com", "h", "Stranger", Role.CUSTOMER));
        User owner = userRepository.save(new User(null, "so-" + UUID.randomUUID() + "@t.com", "h", "Owner", Role.RESTAURANT));
        Restaurant rest = restaurantRepository.save(new Restaurant(null, owner, "Amma Mess", "Chennai", 13.0827, 80.2707));
        return new BaseActors(customer, stranger, owner, rest);
    }

    @Test
    void whereIsMyOrderReturnsRealLocationEtaAndPersistsInteractionAndEnforcesAuth() throws Exception {
        BaseActors a = seedActors();
        User riderUser = userRepository.save(new User(null, "sr-" + UUID.randomUUID() + "@t.com", "h", "Karthik", Role.RIDER));
        Rider rider = new Rider(null, riderUser, "Karthik", 2);
        rider.updateLocation(13.0600, 80.2500, Instant.now());
        rider = riderRepository.saveAndFlush(rider);

        Order order = new Order(null, a.customer(), a.restaurant(), null, 13.0418, 80.2341, "T Nagar", 19000, "INR", "[]");
        order.setPaymentStatus(PaymentStatus.SUCCEEDED);
        order.setStatus(OrderStatus.PICKED_UP);
        order.setPickedUpAt(Instant.now().minusSeconds(300));
        order.setAssignedRider(rider);
        order = orderRepository.saveAndFlush(order);

        String custToken = jwtService.generateToken(a.customer());
        String strangerToken = jwtService.generateToken(a.stranger());

        // Stranger blocked
        mockMvc.perform(post("/api/support/ask")
                        .header("Authorization", "Bearer " + strangerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"order_id": "%s", "question": "Where is my order?"}
                                """.formatted(order.getId())))
                .andExpect(status().isForbidden());

        // Owner gets real grounded answer
        mockMvc.perform(post("/api/support/ask")
                        .header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"order_id": "%s", "question": "Where is my order?"}
                                """.formatted(order.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.delay_category").value("NO_DELAY"))
                .andExpect(jsonPath("$.grounded_source").value("DETERMINISTIC_DB_GROUNDED"))
                .andExpect(jsonPath("$.facts.assigned_rider_name").value("Karthik"))
                .andExpect(jsonPath("$.facts.rider_lat").value(13.06))
                .andExpect(jsonPath("$.facts.eta_seconds").isNumber())
                .andExpect(jsonPath("$.answer", containsString("PICKED_UP")))
                .andExpect(jsonPath("$.answer", containsString("Karthik")))
                .andExpect(jsonPath("$.answer", containsString("13.06000")));

        assertThat(interactionRepository.findByOrderIdOrderByCreatedAtDesc(order.getId())).hasSize(1);

        // Customer can inspect history
        mockMvc.perform(get("/api/support/orders/" + order.getId() + "/interactions")
                        .header("Authorization", "Bearer " + custToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void missingDataAndDelayClassificationsAreAccurate() throws Exception {
        BaseActors a = seedActors();
        String custToken = jwtService.generateToken(a.customer());

        // 1. Unpaid order without rider -> PAYMENT_PENDING, explicitly reports unavailable location/ETA
        Order unpaid = orderRepository.saveAndFlush(
                new Order(null, a.customer(), a.restaurant(), null, 13.09, 80.28, "Addr", 10000, "INR", "[]")
        );
        mockMvc.perform(post("/api/support/ask")
                        .header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"order_id": "%s", "question": "Why is my order late?"}
                                """.formatted(unpaid.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.delay_category").value("PAYMENT_PENDING"))
                .andExpect(jsonPath("$.answer", containsString("unavailable")))
                .andExpect(jsonPath("$.facts.eta_seconds").doesNotExist());

        // 2. Restaurant prep delay (accepted 30 mins ago)
        Order prepDelayed = new Order(null, a.customer(), a.restaurant(), null, 13.09, 80.28, "Addr", 10000, "INR", "[]");
        prepDelayed.setPaymentStatus(PaymentStatus.SUCCEEDED);
        prepDelayed.setStatus(OrderStatus.ACCEPTED);
        prepDelayed.setAcceptedAt(Instant.now().minusSeconds(1800));
        prepDelayed = orderRepository.saveAndFlush(prepDelayed);

        mockMvc.perform(post("/api/support/ask")
                        .header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"order_id": "%s", "question": "Why is my order late?"}
                                """.formatted(prepDelayed.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.delay_category").value("RESTAURANT_PREP_DELAY"));

        // 3. Dispatch search delay (READY unassigned with expired offer)
        Order dispatchDelayed = new Order(null, a.customer(), a.restaurant(), null, 13.09, 80.28, "Addr", 10000, "INR", "[]");
        dispatchDelayed.setPaymentStatus(PaymentStatus.SUCCEEDED);
        dispatchDelayed.setStatus(OrderStatus.READY);
        dispatchDelayed.setReadyAt(Instant.now().minusSeconds(600));
        dispatchDelayed = orderRepository.saveAndFlush(dispatchDelayed);

        User ru = userRepository.save(new User(null, "srd-" + UUID.randomUUID() + "@t.com", "h", "R", Role.RIDER));
        Rider r = riderRepository.saveAndFlush(new Rider(null, ru, "R", 2));
        DispatchOffer exp = new DispatchOffer(dispatchDelayed, r, 200.0, 1, Instant.now().minusSeconds(90), Instant.now().minusSeconds(60));
        exp.setStatus(OfferStatus.EXPIRED);
        offerRepository.saveAndFlush(exp);

        mockMvc.perform(post("/api/support/ask")
                        .header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"order_id": "%s", "question": "Why is my order late?"}
                                """.formatted(dispatchDelayed.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.delay_category").value("DISPATCH_SEARCH_DELAY"));

        // 4. Payment failed with recorded reason
        Order payFailed = new Order(null, a.customer(), a.restaurant(), null, 13.09, 80.28, "Addr", 10000, "INR", "[]");
        payFailed.setPaymentStatus(PaymentStatus.FAILED);
        payFailed = orderRepository.saveAndFlush(payFailed);
        Payment failedPayment = new Payment(payFailed, "pay_fail_" + UUID.randomUUID(), 10000, "INR", PaymentStatus.FAILED);
        failedPayment.setFailureReason("Card declined");
        paymentRepository.saveAndFlush(failedPayment);

        mockMvc.perform(post("/api/support/ask")
                        .header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"order_id": "%s", "question": "Why is my order late?"}
                                """.formatted(payFailed.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.delay_category").value("PAYMENT_FAILED"))
                .andExpect(jsonPath("$.answer", containsString("Card declined")));

        // 5. Customer with zero orders omitting order_id never hallucinates
        String strangerToken = jwtService.generateToken(a.stranger());
        mockMvc.perform(post("/api/support/ask")
                        .header("Authorization", "Bearer " + strangerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question": "Where is my order?"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.delay_category").value("UNKNOWN"))
                .andExpect(jsonPath("$.answer", containsString("could not find an order")));
    }
}
