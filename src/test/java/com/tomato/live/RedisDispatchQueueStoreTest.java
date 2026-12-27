package com.tomato.live;

import com.tomato.live.common.config.TomatoProperties;
import com.tomato.live.dispatch.DispatchJob;
import com.tomato.live.dispatch.RedisDispatchQueueStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RedisDispatchQueueStoreTest {

    @Mock StringRedisTemplate redisTemplate;
    @Mock StreamOperations<String, Object, Object> streamOps;
    @Mock ZSetOperations<String, String> zsetOps;

    private RedisDispatchQueueStore store;

    @BeforeEach
    void setUp() {
        store = new RedisDispatchQueueStore(redisTemplate, new TomatoProperties());
    }

    @Test
    void enqueueAndConsumerGroupAndAckUseExpectedRedisStreamCommands() {
        when(redisTemplate.opsForStream()).thenReturn(streamOps);

        UUID orderId = UUID.randomUUID();
        store.enqueue(new DispatchJob(orderId, 1, Instant.now()));
        verify(streamOps).add(eq("dispatch:jobs"), anyMap());

        store.ensureConsumerGroup();
        verify(streamOps).createGroup("dispatch:jobs", ReadOffset.from("0-0"), "dispatch-workers");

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
