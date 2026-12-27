package com.tomato.live;

import com.tomato.live.common.config.TomatoProperties;
import com.tomato.live.dispatch.DispatchJob;
import com.tomato.live.dispatch.QueuedDispatchJob;
import com.tomato.live.dispatch.RedisDispatchQueueStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisStreamCommands;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RedisDispatchQueueStoreTest {

    @Mock StringRedisTemplate redisTemplate;
    @Mock StreamOperations<String, Object, Object> streamOps;
    @Mock ZSetOperations<String, String> zsetOps;
    @Mock RedisConnection redisConnection;
    @Mock RedisStreamCommands streamCommands;

    private RedisDispatchQueueStore store;

    @BeforeEach
    void setUp() {
        store = new RedisDispatchQueueStore(redisTemplate, new TomatoProperties());
    }

    @Test
    @SuppressWarnings("unchecked")
    void ensureConsumerGroupPassesMkstreamTrue() {
        when(redisConnection.streamCommands()).thenReturn(streamCommands);
        when(redisTemplate.execute(any(RedisCallback.class))).thenAnswer(inv -> {
            RedisCallback<String> cb = inv.getArgument(0);
            return cb.doInRedis(redisConnection);
        });

        store.ensureConsumerGroup();

        verify(streamCommands).xGroupCreate(
                eq("dispatch:jobs".getBytes(StandardCharsets.UTF_8)),
                eq("dispatch-workers"),
                eq(ReadOffset.from("0-0")),
                eq(true) // MUST be true so fresh Redis creates stream automatically!
        );
    }

    @Test
    @SuppressWarnings("unchecked")
    void ensureConsumerGroupTreatsWrappedBusyGroupAsIdempotentSuccess() {
        RuntimeException nestedBusy = new RuntimeException("BUSYGROUP Consumer Group name already exists");
        when(redisTemplate.execute(any(RedisCallback.class)))
                .thenThrow(new RedisSystemException("Error in execution", nestedBusy));

        assertThatCode(() -> store.ensureConsumerGroup()).doesNotThrowAnyException();
    }

    @Test
    @SuppressWarnings("unchecked")
    void ensureConsumerGroupRethrowsNonBusyGroupErrorsWithRootCause() {
        RuntimeException nestedErr = new RuntimeException("NOAUTH Authentication required.");
        RedisSystemException wrapped = new RedisSystemException("Error in execution", nestedErr);
        when(redisTemplate.execute(any(RedisCallback.class))).thenThrow(wrapped);

        assertThatThrownBy(() -> store.ensureConsumerGroup()).isSameAs(wrapped);
        assertThat(RedisDispatchQueueStore.rootCauseMessage(wrapped))
                .isEqualTo("NOAUTH Authentication required.");
    }

    @Test
    void enqueueReadAndAckUseExpectedRedisStreamCommands() {
        when(redisTemplate.opsForStream()).thenReturn(streamOps);

        UUID orderId = UUID.randomUUID();
        Instant now = Instant.now();
        store.enqueue(new DispatchJob(orderId, 1, now));
        verify(streamOps).add(eq("dispatch:jobs"), anyMap());

        MapRecord<String, Object, Object> rec = MapRecord.<String, Object, Object>create(
                "dispatch:jobs",
                Map.of("orderId", orderId.toString(), "attemptNumber", "1", "enqueuedAt", now.toString())
        ).withId(RecordId.of("1700000000000-0"));
        when(streamOps.read(any(Consumer.class), any(StreamReadOptions.class), any(StreamOffset.class)))
                .thenReturn(List.of(rec));

        List<QueuedDispatchJob> jobs = store.readJobs("worker-test", 10);
        assertThat(jobs).hasSize(1);
        assertThat(jobs.get(0).recordId()).isEqualTo("1700000000000-0");
        assertThat(jobs.get(0).job().orderId()).isEqualTo(orderId);
        assertThat(jobs.get(0).job().attemptNumber()).isEqualTo(1);

        store.ack("1700000000000-0");
        verify(streamOps).acknowledge("dispatch:jobs", "dispatch-workers", "1700000000000-0");
    }

    @Test
    void offerExpiryZsetScheduleQueryAndRemoveWork() {
        when(redisTemplate.opsForZSet()).thenReturn(zsetOps);

        UUID offerId = UUID.randomUUID();
        Instant expiresAt = Instant.ofEpochMilli(1_700_000_030_000L);
        store.scheduleOfferExpiry(offerId, expiresAt);
        verify(zsetOps).add("dispatch:offer_expirations", offerId.toString(), 1_700_000_030_000.0);

        when(zsetOps.rangeByScore("dispatch:offer_expirations", Double.NEGATIVE_INFINITY, 1_700_000_030_000.0))
                .thenReturn(Set.of(offerId.toString()));
        assertThat(store.findDueOfferExpirations(expiresAt)).containsExactly(offerId);

        store.removeOfferExpiry(offerId);
        verify(zsetOps).remove("dispatch:offer_expirations", offerId.toString());
    }
}
