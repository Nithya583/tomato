package com.tomato.live.restaurant;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

public final class RestaurantDtos {

    private RestaurantDtos() {
    }

    public record CreateRestaurantRequest(
            @NotBlank @Size(max = 255) String name,
            @Size(max = 500) String address,
            @DecimalMin("-90.0") @DecimalMax("90.0") double lat,
            @DecimalMin("-180.0") @DecimalMax("180.0") double lng
    ) {
    }

    public record UpdateRestaurantRequest(
            @Size(max = 255) String name,
            @Size(max = 500) String address,
            @DecimalMin("-90.0") @DecimalMax("90.0") Double lat,
            @DecimalMin("-180.0") @DecimalMax("180.0") Double lng,
            Boolean open
    ) {
    }

    public record RestaurantResponse(
            UUID id,
            UUID ownerId,
            String name,
            String address,
            double lat,
            double lng,
            boolean open,
            Instant createdAt
    ) {
        public static RestaurantResponse from(Restaurant r) {
            return new RestaurantResponse(
                    r.getId(),
                    r.getOwner().getId(),
                    r.getName(),
                    r.getAddress(),
                    r.getLat(),
                    r.getLng(),
                    r.isOpen(),
                    r.getCreatedAt()
            );
        }
    }
}
