package com.tomato.live.rider;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.live.dispatch.DispatchOffer;
import com.tomato.live.dispatch.OfferStatus;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;

import java.time.Instant;
import java.util.UUID;

public final class RiderDtos {

    private RiderDtos() {
    }

    public record UpdateLocationRequest(
            @DecimalMin("-90.0") @DecimalMax("90.0") double lat,
            @DecimalMin("-180.0") @DecimalMax("180.0") double lng
    ) {
    }

    public record LocationUpdateResponse(
            @JsonProperty("rider_id") UUID riderId,
            RiderStatus status,
            double lat,
            double lng,
            @JsonProperty("active_order_count") int activeOrderCount,
            @JsonProperty("max_capacity") int maxCapacity,
            @JsonProperty("last_location_at") Instant lastLocationAt,
            @JsonProperty("indexed_in_geo") boolean indexedInGeo
    ) {
    }

    public record RiderProfileResponse(
            UUID id,
            @JsonProperty("user_id") UUID userId,
            String name,
            RiderStatus status,
            @JsonProperty("active_order_count") int activeOrderCount,
            @JsonProperty("max_capacity") int maxCapacity,
            @JsonProperty("current_lat") Double currentLat,
            @JsonProperty("current_lng") Double currentLng,
            @JsonProperty("last_location_at") Instant lastLocationAt
    ) {
        public static RiderProfileResponse from(Rider rider) {
            return new RiderProfileResponse(
                    rider.getId(),
                    rider.getUser().getId(),
                    rider.getName(),
                    rider.getStatus(),
                    rider.getActiveOrderCount(),
                    rider.getMaxCapacity(),
                    rider.getCurrentLat(),
                    rider.getCurrentLng(),
                    rider.getLastLocationAt()
            );
        }
    }

    public record RiderOfferResponse(
            UUID id,
            @JsonProperty("order_id") UUID orderId,
            @JsonProperty("rider_id") UUID riderId,
            OfferStatus status,
            @JsonProperty("distance_meters") double distanceMeters,
            @JsonProperty("attempt_number") int attemptNumber,
            @JsonProperty("offered_at") Instant offeredAt,
            @JsonProperty("expires_at") Instant expiresAt,
            @JsonProperty("responded_at") Instant respondedAt,
            @JsonProperty("restaurant_id") UUID restaurantId,
            @JsonProperty("restaurant_name") String restaurantName,
            @JsonProperty("restaurant_lat") double restaurantLat,
            @JsonProperty("restaurant_lng") double restaurantLng,
            @JsonProperty("delivery_lat") double deliveryLat,
            @JsonProperty("delivery_lng") double deliveryLng,
            @JsonProperty("delivery_address") String deliveryAddress
    ) {
        public static RiderOfferResponse from(DispatchOffer offer) {
            var order = offer.getOrder();
            var restaurant = order.getRestaurant();
            return new RiderOfferResponse(
                    offer.getId(),
                    order.getId(),
                    offer.getRider().getId(),
                    offer.getStatus(),
                    offer.getDistanceMeters(),
                    offer.getAttemptNumber(),
                    offer.getOfferedAt(),
                    offer.getExpiresAt(),
                    offer.getRespondedAt(),
                    restaurant.getId(),
                    restaurant.getName(),
                    restaurant.getLat(),
                    restaurant.getLng(),
                    order.getDeliveryLat(),
                    order.getDeliveryLng(),
                    order.getDeliveryAddress()
            );
        }
    }
}
