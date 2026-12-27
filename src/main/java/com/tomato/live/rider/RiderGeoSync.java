package com.tomato.live.rider;

import java.time.Instant;
import java.util.UUID;

/**
 * Port interface allowing other modules (like eval actor seeding) to sync a
 * rider's coordinates into Redis GEO without coupling directly to Redis internals.
 */
public interface RiderGeoSync {
    void recordLocation(UUID riderId, double lat, double lng, Instant timestamp);
}
