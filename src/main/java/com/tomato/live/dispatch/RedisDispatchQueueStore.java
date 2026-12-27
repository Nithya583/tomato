package com.tomato.live.dispatch;

import com.tomato.live.common.config.TomatoProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Production Redis Streams + Sorted Set implementation of {@link DispatchQueueStore}.
 *
 * Keys used:
 *  - {@code dispatch:jobs}              : Redis Stream carrying {orderId, attemptNumber, enqueuedAt}
 *  - {@code dispatch-workers}           : Consumer group ensuring each job is delivered to ONE worker
 *  - {@code dispatch:offer_expirations} : Redis ZSET mapping offerId -> expiresAtEpochMs
 */
@Service
@ConditionalOnProperty(name = "tomato.dispatch.worker-enabled", havingValue = "true", matchIfMissing = true)
public class RedisDispatchQueueStore implements DispatchQueueStore {

    private static final Logger log = LoggerFactory.getLogger(RedisDispatchQueueStore.class);

    private final StringRedisTemplate redisTemplate;
    private final String streamKey;
    private final String consumerGroup;
    private final String expiryZsetKey;

    public RedisDispatchQueueStore(StringRedisTemplate redisTemplate, TomatoProperties properties) {
        this.redisTemplate = redisTemplate;
        this.streamKey = properties.getDispatch().getStreamKey();
        this.consumerGroup = properties.getDispatch().getConsumerGroup();
        this.expiryZsetKey = properties.getDispatch().getExpiryZsetKey();
    }

    @Override
    public void enqueue(DispatchJob job) {
        Map<String, String> payload = Map.of(
                "orderId", job.orderId().toString(),
                "attemptNumber", Integer.toString(job.attemptNumber()),
                "enqueuedAt", job.enqueuedAt().toString()
        );
        redisTemplate.opsForStream().add(streamKey, payload);
        log.debug("Enqueued dispatch job for order {} (attempt={})", job.orderId(), job.attemptNumber());
    }

    @Override
    public void ensureConsumerGroup() {
        byte[] keyBytes = streamKey.getBytes(StandardCharsets.UTF_8);
        try {
            // IMPORTANT: StreamOperations.createGroup(...) passes mkstream=false in Spring Data Redis 3.2.5,
            // which fails with NOGROUP/key-missing on a fresh Redis instance where dispatch:jobs doesn't exist yet.
            // Call streamCommands().xGroupCreate(..., mkstream=true) directly so the stream is created atomically.
            redisTemplate.execute((RedisCallback<String>) connection ->
                    connection.streamCommands().xGroupCreate(keyBytes, consumerGroup, ReadOffset.from("0-0"), true));
            log.info("Initialized Redis Stream '{}' with consumer group '{}' (mkstream=true)", streamKey, consumerGroup);
        } catch (RedisSystemException ex) {
            if (isBusyGroupError(ex)) {
                log.info("Redis Stream consumer group '{}' already exists on stream '{}'", consumerGroup, streamKey);
                return;
            }
            throw ex;
        }
    }

    public static boolean isBusyGroupError(Throwable ex) {
        Throwable current = ex;
        while (current != null) {
            String msg = current.getMessage();
            if (msg != null && msg.contains("BUSYGROUP")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    public static String rootCauseMessage(Throwable ex) {
        Throwable root = ex;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getMessage() != null ? root.getMessage() : root.getClass().getSimpleName();
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<QueuedDispatchJob> readJobs(String consumerName, int count) {
        List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream().read(
                Consumer.from(consumerGroup, consumerName),
                StreamReadOptions.empty().count(count),
                StreamOffset.create(streamKey, ReadOffset.lastConsumed())
        );
        if (records == null || records.isEmpty()) {
            return Collections.emptyList();
        }

        List<QueuedDispatchJob> jobs = new ArrayList<>(records.size());
        for (MapRecord<String, Object, Object> rec : records) {
            try {
                Map<Object, Object> body = rec.getValue();
                UUID orderId = UUID.fromString(String.valueOf(body.get("orderId")));
                int attempt = Integer.parseInt(String.valueOf(body.getOrDefault("attemptNumber", "1")));
                Instant enqueuedAt = Instant.parse(String.valueOf(body.getOrDefault("enqueuedAt", Instant.now().toString())));
                jobs.add(new QueuedDispatchJob(rec.getId().getValue(), new DispatchJob(orderId, attempt, enqueuedAt)));
            } catch (Exception ex) {
                log.warn("Acknowledging malformed dispatch stream record {}: {}", rec.getId(), ex.getMessage());
                ack(rec.getId().getValue());
            }
        }
        return jobs;
    }

    @Override
    public void ack(String recordId) {
        redisTemplate.opsForStream().acknowledge(streamKey, consumerGroup, recordId);
        redisTemplate.opsForStream().delete(streamKey, recordId); // keep the stream from growing forever
    }

    @Override
    public void scheduleOfferExpiry(UUID offerId, Instant expiresAt) {
        redisTemplate.opsForZSet().add(expiryZsetKey, offerId.toString(), expiresAt.toEpochMilli());
    }

    @Override
    public List<UUID> findDueOfferExpirations(Instant now) {
        Set<String> ids = redisTemplate.opsForZSet()
                .rangeByScore(expiryZsetKey, Double.NEGATIVE_INFINITY, now.toEpochMilli());
        if (ids == null || ids.isEmpty()) {
            return Collections.emptyList();
        }
        List<UUID> due = new ArrayList<>(ids.size());
        for (String id : ids) {
            try {
                due.add(UUID.fromString(id));
            } catch (IllegalArgumentException ex) {
                redisTemplate.opsForZSet().remove(expiryZsetKey, id);
            }
        }
        return due;
    }

    @Override
    public void removeOfferExpiry(UUID offerId) {
        redisTemplate.opsForZSet().remove(expiryZsetKey, offerId.toString());
    }
}
