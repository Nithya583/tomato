package com.tomato.live.dispatch;

import java.time.Instant;
import java.util.UUID;

public record DispatchJob(UUID orderId, int attemptNumber, Instant enqueuedAt) {
}
