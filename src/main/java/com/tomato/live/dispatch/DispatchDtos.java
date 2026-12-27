package com.tomato.live.dispatch;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.live.order.OrderStatus;

import java.time.Instant;
import java.util.UUID;

public final class DispatchDtos {

    private DispatchDtos() {
    }

    public record AcceptOfferResponse(
            @JsonProperty("offer_id") UUID offerId,
            @JsonProperty("order_id") UUID orderId,
            @JsonProperty("rider_id") UUID riderId,
            @JsonProperty("offer_status") OfferStatus offerStatus,
            @JsonProperty("order_status") OrderStatus orderStatus,
            @JsonProperty("rider_active_order_count") int riderActiveOrderCount,
            @JsonProperty("rider_max_capacity") int riderMaxCapacity,
            @JsonProperty("accepted_at") Instant acceptedAt
    ) {
    }

    public enum DispatchOutcome {
        OFFER_CREATED,
        OFFER_ALREADY_PENDING,
        ALREADY_ASSIGNED_OR_INACTIVE,
        NO_ELIGIBLE_RIDER,
        MAX_ROUNDS_REACHED
    }

    public record DispatchResult(DispatchOutcome outcome, UUID offerId, UUID riderId) {
    }
}
