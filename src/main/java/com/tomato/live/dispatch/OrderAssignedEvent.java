package com.tomato.live.dispatch;

import java.time.Instant;
import java.util.UUID;

/**
 * Emitted AFTER_COMMIT when a rider successfully accepts a dispatch offer.
 */
public record OrderAssignedEvent(UUID orderId, UUID riderId, Instant assignedAt) {
}
