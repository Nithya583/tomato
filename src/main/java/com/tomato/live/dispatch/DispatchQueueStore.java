package com.tomato.live.dispatch;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Abstraction over the asynchronous dispatch queue (Redis Streams) and
 * offer expiration scheduler (Redis Sorted Set).
 */
public interface DispatchQueueStore {

    void enqueue(DispatchJob job);

    void ensureConsumerGroup();

    List<QueuedDispatchJob> readJobs(String consumerName, int count);

    void ack(String recordId);

    void scheduleOfferExpiry(UUID offerId, Instant expiresAt);

    List<UUID> findDueOfferExpirations(Instant now);

    void removeOfferExpiry(UUID offerId);
}
