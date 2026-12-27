package com.tomato.live.support;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.order.PaymentStatus;
import com.tomato.live.rider.RiderStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

public final class SupportDtos {

    private SupportDtos() {
    }

    public record AskSupportRequest(
            @JsonProperty("order_id") UUID orderId,
            @NotBlank @Size(max = 1000) String question
    ) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OrderFactsSnapshot(
            @JsonProperty("order_id") UUID orderId,
            OrderStatus status,
            @JsonProperty("payment_status") PaymentStatus paymentStatus,
            @JsonProperty("restaurant_name") String restaurantName,
            @JsonProperty("assigned_rider_id") UUID assignedRiderId,
            @JsonProperty("assigned_rider_name") String assignedRiderName,
            @JsonProperty("rider_status") RiderStatus riderStatus,
            @JsonProperty("rider_lat") Double riderLat,
            @JsonProperty("rider_lng") Double riderLng,
            @JsonProperty("rider_last_location_at") Instant riderLastLocationAt,
            @JsonProperty("distance_meters") Double distanceMeters,
            @JsonProperty("eta_seconds") Integer etaSeconds,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("accepted_at") Instant acceptedAt,
            @JsonProperty("ready_at") Instant readyAt,
            @JsonProperty("picked_up_at") Instant pickedUpAt,
            @JsonProperty("delivered_at") Instant deliveredAt,
            @JsonProperty("cancelled_at") Instant cancelledAt,
            @JsonProperty("cancellation_reason") String cancellationReason,
            @JsonProperty("last_payment_failure_reason") String lastPaymentFailureReason,
            @JsonProperty("total_offers") int totalOffers,
            @JsonProperty("expired_offers") int expiredOffers,
            @JsonProperty("pending_offers") int pendingOffers,
            @JsonProperty("delay_category") DelayCategory delayCategory,
            @JsonProperty("delay_reason") String delayReason
    ) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AskSupportResponse(
            @JsonProperty("interaction_id") UUID interactionId,
            @JsonProperty("order_id") UUID orderId,
            String answer,
            @JsonProperty("delay_category") DelayCategory delayCategory,
            @JsonProperty("delay_reason") String delayReason,
            @JsonProperty("grounded_source") String groundedSource,
            OrderFactsSnapshot facts,
            @JsonProperty("created_at") Instant createdAt
    ) {
    }

    public record SupportInteractionSummary(
            UUID id,
            @JsonProperty("order_id") UUID orderId,
            String question,
            String answer,
            @JsonProperty("delay_category") DelayCategory delayCategory,
            @JsonProperty("created_at") Instant createdAt
    ) {
        public static SupportInteractionSummary from(SupportInteraction i) {
            return new SupportInteractionSummary(
                    i.getId(),
                    i.getOrder() != null ? i.getOrder().getId() : null,
                    i.getQuestion(),
                    i.getAnswer(),
                    i.getDelayCategory(),
                    i.getCreatedAt()
            );
        }
    }
}
