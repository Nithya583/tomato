package com.tomato.live.rider;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Geospatial and heartbeat store for online riders.
 * Backed by Redis GEO + Sorted Set in production ({@link RedisRiderGeoStore}).
 */
public interface RiderGeoStore extends RiderGeoSync {

    @Override
    void recordLocation(UUID riderId, double lat, double lng, Instant timestamp);

    List<NearbyRider> findNearestRiders(double lat, double lng, double radiusKm, int limit);

    List<UUID> findStaleRiderIds(Instant cutoff);

    void removeRider(UUID riderId);
}
