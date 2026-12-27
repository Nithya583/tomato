package com.tomato.live.rider;

import java.time.Instant;
import java.util.UUID;

/**
 * Domain event emitted after a rider's location update is persisted.
 * Step 8's SSE live tracking listens to this to push real-time coordinates & ETA.
 */
public record RiderLocationUpdatedEvent(
        UUID riderId,
        double lat,
        double lng,
        Instant timestamp
) {
}
