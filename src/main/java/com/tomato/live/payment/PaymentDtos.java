package com.tomato.live.payment;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.live.order.PaymentStatus;

import java.util.UUID;

public final class PaymentDtos {

    private PaymentDtos() {
    }

    public record WebhookResponse(
            String status,
            @JsonProperty("event_id") String eventId,
            @JsonProperty("order_id") UUID orderId,
            @JsonProperty("payment_status") PaymentStatus paymentStatus,
            @JsonProperty("idempotent_replay") boolean idempotentReplay
    ) {
    }
}
