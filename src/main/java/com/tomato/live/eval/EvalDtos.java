package com.tomato.live.eval;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.UUID;

public final class EvalDtos {

    private EvalDtos() {
    }

    public record Coordinates(
            @DecimalMin("-90.0") @DecimalMax("90.0") double lat,
            @DecimalMin("-180.0") @DecimalMax("180.0") double lng
    ) {
    }

    public record EvalActorsRequest(
            @Min(1) @Max(500) int riders,
            @Min(1) @Max(100) int restaurants,
            @Min(1) @Max(500) int customers,
            @NotNull @Valid Coordinates near,
            @JsonProperty("rider_capacity") @Min(1) @Max(20) Integer riderCapacity
    ) {
        public EvalActorsRequest {
            if (riderCapacity == null) {
                riderCapacity = 2;
            }
        }
    }

    public record RiderActor(
            UUID id,
            @JsonProperty("user_id") UUID userId,
            String token,
            double lat,
            double lng,
            int capacity
    ) {
    }

    public record RestaurantActor(
            UUID id,
            @JsonProperty("owner_id") UUID ownerId,
            String token,
            double lat,
            double lng
    ) {
    }

    public record CustomerActor(
            UUID id,
            String token
    ) {
    }

    public record EvalActorsResponse(
            List<RiderActor> riders,
            List<RestaurantActor> restaurants,
            List<CustomerActor> customers
    ) {
    }
}
