package com.tomato.live.dispatch;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Background worker consuming dispatch jobs from Redis Streams using a consumer group.
 * Multiple application instances can run this safely in parallel:
 *   - Consumer groups prevent two workers from picking the same job message.
 *   - PostgreSQL row locks + partial unique indexes guarantee correctness even if jobs overlap.
 */
@Component
@ConditionalOnProperty(name = "tomato.dispatch.worker-enabled", havingValue = "true", matchIfMissing = true)
public class DispatchWorker {

    private static final Logger log = LoggerFactory.getLogger(DispatchWorker.class);

    private static final long INITIAL_RETRY_BACKOFF_MS = 5_000L;
    private static final long MAX_RETRY_BACKOFF_MS = 30_000L;

    private final DispatchQueueStore queueStore;
    private final DispatchService dispatchService;
    private final String consumerName = "worker-" + UUID.randomUUID().toString().substring(0, 8);
    private volatile boolean groupInitialized = false;
    private volatile long retryBackoffMs = INITIAL_RETRY_BACKOFF_MS;
    private volatile long nextInitAttemptEpochMs = 0L;

    public DispatchWorker(DispatchQueueStore queueStore, DispatchService dispatchService) {
        this.queueStore = queueStore;
        this.dispatchService = dispatchService;
    }

    @PostConstruct
    void init() {
        tryEnsureGroup();
    }

    @Scheduled(fixedDelayString = "${tomato.dispatch.poll-interval-ms:250}")
    public void pollAndDispatch() {
        if (!tryEnsureGroup()) {
            return;
        }
        try {
            List<QueuedDispatchJob> jobs = queueStore.readJobs(consumerName, 10);
            for (QueuedDispatchJob queued : jobs) {
                try {
                    dispatchService.dispatchOrder(queued.job().orderId(), queued.job().attemptNumber());
                    queueStore.ack(queued.recordId());
                } catch (Exception ex) {
                    log.error("Failed processing dispatch job {} for order {}",
                            queued.recordId(), queued.job().orderId(), ex);
                }
            }
        } catch (Exception ex) {
            log.warn("Dispatch worker poll failed: {}", ex.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "${tomato.dispatch.expiry-sweep-ms:1000}")
    public void sweepExpiredOffers() {
        try {
            dispatchService.expireDueOffers();
        } catch (Exception ex) {
            log.warn("Offer expiry sweep failed: {}", ex.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "${tomato.dispatch.db-reconcile-ms:5000}")
    public void reconcileReadyOrders() {
        try {
            dispatchService.reconcileUnassignedReadyOrders();
        } catch (Exception ex) {
            log.warn("Dispatch reconciliation failed: {}", ex.getMessage());
        }
    }

    private boolean tryEnsureGroup() {
        if (groupInitialized) {
            return true;
        }
        long nowMs = Instant.now().toEpochMilli();
        if (nowMs < nextInitAttemptEpochMs) {
            return false;
        }
        try {
            queueStore.ensureConsumerGroup();
            groupInitialized = true;
            retryBackoffMs = INITIAL_RETRY_BACKOFF_MS;
            nextInitAttemptEpochMs = 0L;
            return true;
        } catch (Exception ex) {
            String cause = RedisDispatchQueueStore.rootCauseMessage(ex);
            log.warn("Redis Stream consumer group not ready yet (cause='{}', next retry in {}s)",
                    cause, retryBackoffMs / 1000);
            nextInitAttemptEpochMs = nowMs + retryBackoffMs;
            retryBackoffMs = Math.min(retryBackoffMs * 2, MAX_RETRY_BACKOFF_MS);
            return false;
        }
    }
}
