package com.tomato.live.dispatch;

import com.tomato.live.order.OrderEvents.OrderReadyEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Optional;

/**
 * Publishes a dispatch job to Redis Streams STRICTLY AFTER PostgreSQL commits
 * the order's transition to READY.
 *
 * This guarantees:
 *  1. Dispatch NEVER runs inside the HTTP request thread.
 *  2. A rolled-back order transition NEVER leaks a phantom job into Redis.
 */
@Component
public class DispatchReadyEventListener {

    private static final Logger log = LoggerFactory.getLogger(DispatchReadyEventListener.class);

    private final Optional<DispatchQueueStore> queueStore;

    public DispatchReadyEventListener(Optional<DispatchQueueStore> queueStore) {
        this.queueStore = queueStore;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderReady(OrderReadyEvent event) {
        queueStore.ifPresentOrElse(
                store -> {
                    store.enqueue(new DispatchJob(event.orderId(), 1, event.readyAt()));
                    log.info("Published async dispatch job for READY order {}", event.orderId());
                },
                () -> log.debug("DispatchQueueStore disabled; skipping enqueue for order {}", event.orderId())
        );
    }
}
