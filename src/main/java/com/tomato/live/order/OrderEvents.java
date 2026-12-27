package com.tomato.live.order;

import java.time.Instant;
import java.util.UUID;

/**
 * Spring domain events published inside OrderService and consumed AFTER_COMMIT
 * by the async dispatch worker (Step 7) and SSE tracking broadcaster (Step 8).
 */
public final class OrderEvents {

    private OrderEvents() {
    }

    public record OrderReadyEvent(UUID orderId, Instant readyAt) {
    }

    public record OrderStatusChangedEvent(
            UUID orderId,
            OrderStatus fromStatus,
            OrderStatus toStatus,
            UUID changedByUserId,
            String reason,
            Instant occurredAt
    ) {
    }
}
