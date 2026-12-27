package com.tomato.live;

import com.tomato.live.auth.JwtService;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.PaymentStatus;
import com.tomato.live.payment.PaymentWebhookEventRepository;
import com.tomato.live.payment.WebhookSignatureVerifier;
import com.tomato.live.restaurant.Restaurant;
import com.tomato.live.restaurant.RestaurantRepository;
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

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PaymentWebhookIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired WebhookSignatureVerifier verifier;
    @Autowired UserRepository userRepository;
    @Autowired RestaurantRepository restaurantRepository;
    @Autowired OrderRepository orderRepository;
    @Autowired PaymentWebhookEventRepository webhookEventRepository;
    @Autowired JwtService jwtService;

    private String sign(long ts, byte[] body) {
        return "t=" + ts + ",v1=" + HexFormat.of().formatHex(verifier.computeHmac(ts, body));
    }

    private record TestOrder(Order order, User owner) {}

    private TestOrder createSampleOrder(long amountCents) {
        User customer = userRepository.save(new User(null, "pc-" + UUID.randomUUID() + "@t.com", "h", "Cust", Role.CUSTOMER));
        User owner = userRepository.save(new User(null, "po-" + UUID.randomUUID() + "@t.com", "h", "Owner", Role.RESTAURANT));
        Restaurant rest = restaurantRepository.save(new Restaurant(null, owner, "Idli Corner", "Chennai", 13.08, 80.27));
        Order order = orderRepository.saveAndFlush(new Order(null, customer, rest, null, 13.09, 80.28, "Addr", amountCents, "INR", "[]"));
        return new TestOrder(order, owner);
    }

    @Test
    void fullWebhookSecurityIdempotencyAndOrderGatingFlow() throws Exception {
        TestOrder fixture = createSampleOrder(25000);
        Order order = fixture.order();
        String ownerToken = jwtService.generateToken(fixture.owner());
        long nowTs = Instant.now().getEpochSecond();

        String evtId = "evt_" + UUID.randomUUID();
        String successJson = """
                {
                  "event_id": "%s",
                  "event_type": "payment.succeeded",
                  "order_id": "%s",
                  "provider_payment_id": "pay_%s",
                  "amount_cents": 25000
                }
                """.formatted(evtId, order.getId(), UUID.randomUUID());
        byte[] successBytes = successJson.getBytes(StandardCharsets.UTF_8);

        // 1. Forged signature rejected
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", "t=" + nowTs + ",v1=deadbeef")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(successBytes))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_WEBHOOK_SIGNATURE"));

        // 2. Stale timestamp rejected
        long staleTs = nowTs - 600;
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", sign(staleTs, successBytes))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(successBytes))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_WEBHOOK_TIMESTAMP"));

        // 3. Unsupported event type rejected
        byte[] badEventBytes = """
                {"event_id":"evt_bad_%s","event_type":"order.hacked","order_id":"%s"}
                """.formatted(UUID.randomUUID(), order.getId()).getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", sign(nowTs, badEventBytes))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badEventBytes))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_EVENT_TYPE"));

        // 4. Amount mismatch rejected
        byte[] badAmtBytes = """
                {"event_id":"evt_amt_%s","event_type":"payment.succeeded","order_id":"%s","amount_cents":100}
                """.formatted(UUID.randomUUID(), order.getId()).getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", sign(nowTs, badAmtBytes))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badAmtBytes))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PAYMENT_AMOUNT_MISMATCH"));

        // 5. Valid payment.succeeded succeeds and unlocks order acceptance
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", sign(nowTs, successBytes))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(successBytes))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("processed"))
                .andExpect(jsonPath("$.payment_status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.idempotent_replay").value(false));

        assertThat(orderRepository.findById(order.getId()).orElseThrow().getPaymentStatus())
                .isEqualTo(PaymentStatus.SUCCEEDED);

        // 6. Duplicate webhook delivery is safely ignored (idempotent replay)
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", sign(nowTs, successBytes))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(successBytes))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("duplicate"))
                .andExpect(jsonPath("$.idempotent_replay").value(true));

        assertThat(webhookEventRepository.findByEventId(evtId)).isPresent();

        // 7. Out-of-order payment.failed MUST NOT downgrade SUCCEEDED payment
        byte[] lateFailBytes = """
                {"event_id":"evt_fail_%s","event_type":"payment.failed","order_id":"%s","failure_reason":"stale"}
                """.formatted(UUID.randomUUID(), order.getId()).getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", sign(nowTs, lateFailBytes))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(lateFailBytes))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payment_status").value("SUCCEEDED"));

        // 8. Restaurant can now ACCEPT the paid order!
        mockMvc.perform(post("/api/orders/" + order.getId() + "/status")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status": "ACCEPTED"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
    }

    @Test
    void paymentFailureMarksOrderFailedAndKeepsItUnacceptable() throws Exception {
        TestOrder fixture = createSampleOrder(15000);
        Order order = fixture.order();
        String ownerToken = jwtService.generateToken(fixture.owner());
        long nowTs = Instant.now().getEpochSecond();

        byte[] failBytes = """
                {"event_id":"evt_f_%s","event_type":"payment.failed","order_id":"%s","failure_reason":"Insufficient funds"}
                """.formatted(UUID.randomUUID(), order.getId()).getBytes(StandardCharsets.UTF_8);

        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", sign(nowTs, failBytes))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(failBytes))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payment_status").value("FAILED"));

        mockMvc.perform(post("/api/orders/" + order.getId() + "/status")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status": "ACCEPTED"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_REQUIRED"));
    }
}
