package com.tomato.live.rider;

import java.util.UUID;

/**
 * Candidate returned from a geospatial nearest-rider search.
 */
public record NearbyRider(UUID riderId, double distanceMeters) {
}
