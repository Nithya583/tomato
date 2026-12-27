package com.tomato.live;

import com.tomato.live.dispatch.DispatchJob;
import com.tomato.live.dispatch.DispatchQueueStore;
import com.tomato.live.dispatch.DispatchService;
import com.tomato.live.dispatch.DispatchWorker;
import com.tomato.live.dispatch.QueuedDispatchJob;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DispatchWorkerTest {

    @Mock DispatchQueueStore queueStore;
    @Mock DispatchService dispatchService;

    @Test
    void backsOffInsteadOfHammeringRedisWhenInitFails() {
        doThrow(new RuntimeException("Connection refused"))
                .when(queueStore).ensureConsumerGroup();

        DispatchWorker worker = new DispatchWorker(queueStore, dispatchService);
        worker.pollAndDispatch();
        worker.pollAndDispatch();
        worker.pollAndDispatch();

        // Should attempt initialization ONCE and skip subsequent polls until backoff expires.
        verify(queueStore, times(1)).ensureConsumerGroup();
    }

    @Test
    void pollsDispatchesAndAcksJobsOnceGroupIsReady() {
        UUID orderId = UUID.randomUUID();
        doNothing().when(queueStore).ensureConsumerGroup();
        when(queueStore.readJobs(anyString(), anyInt()))
                .thenReturn(List.of(new QueuedDispatchJob("1-0", new DispatchJob(orderId, 1, Instant.now()))));

        DispatchWorker worker = new DispatchWorker(queueStore, dispatchService);
        worker.pollAndDispatch();

        verify(queueStore, times(1)).ensureConsumerGroup();
        verify(dispatchService, times(1)).dispatchOrder(orderId, 1);
        verify(queueStore, times(1)).ack("1-0");
    }
}
