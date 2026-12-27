package com.tomato.live.rider;

import com.tomato.live.common.config.TomatoProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Production Redis implementation of {@link RiderGeoStore}.
 *
 * Keys used:
 *  - {@code riders:geo}       : Redis GEO set (backed by a Sorted Set with geohash scores)
 *                               IMPORTANT: Redis GEO expects Point(longitude, latitude)!
 *  - {@code riders:last_seen} : Redis Sorted Set mapping riderId -> last ping unix epoch seconds
 *                               for O(log N + K) detection of stale riders (> 60s silent).
 */
@Service
@ConditionalOnProperty(name = "tomato.rider.redis-enabled", havingValue = "true", matchIfMissing = true)
public class RedisRiderGeoStore implements RiderGeoStore {

    private static final Logger log = LoggerFactory.getLogger(RedisRiderGeoStore.class);

    private final StringRedisTemplate redisTemplate;
    private final String geoKey;
    private final String lastSeenZsetKey;

    public RedisRiderGeoStore(StringRedisTemplate redisTemplate, TomatoProperties properties) {
        this.redisTemplate = redisTemplate;
        this.geoKey = properties.getRider().getGeoKey();
        this.lastSeenZsetKey = properties.getRider().getLastSeenZsetKey();
    }

    @Override
    public void recordLocation(UUID riderId, double lat, double lng, Instant timestamp) {
        String member = riderId.toString();
        // Redis GEO uses (x = longitude, y = latitude)!
        redisTemplate.opsForGeo().add(geoKey, new Point(lng, lat), member);
        redisTemplate.opsForZSet().add(lastSeenZsetKey, member, timestamp.getEpochSecond());
    }

    @Override
    public List<NearbyRider> findNearestRiders(double lat, double lng, double radiusKm, int limit) {
        Circle area = new Circle(new Point(lng, lat), new Distance(radiusKm, Metrics.KILOMETERS));
        RedisGeoCommands.GeoRadiusCommandArgs args = RedisGeoCommands.GeoRadiusCommandArgs
                .newGeoRadiusArgs()
                .includeDistance()
                .sortAscending()
                .limit(limit);

        GeoResults<RedisGeoCommands.GeoLocation<String>> results = redisTemplate.opsForGeo().radius(geoKey, area, args);
        if (results == null || results.getContent().isEmpty()) {
            return Collections.emptyList();
        }

        List<NearbyRider> nearby = new ArrayList<>(results.getContent().size());
        for (GeoResult<RedisGeoCommands.GeoLocation<String>> result : results.getContent()) {
            String name = result.getContent().getName();
            try {
                UUID riderId = UUID.fromString(name);
                double distanceMeters = result.getDistance() != null
                        ? result.getDistance().in(Metrics.KILOMETERS).getValue() * 1000.0
                        : 0.0;
                nearby.add(new NearbyRider(riderId, Math.round(distanceMeters * 100.0) / 100.0));
            } catch (IllegalArgumentException ex) {
                log.warn("Ignoring malformed riderId in Redis GEO set: {}", name);
            }
        }
        return nearby;
    }

    @Override
    public List<UUID> findStaleRiderIds(Instant cutoff) {
        Set<String> members = redisTemplate.opsForZSet()
                .rangeByScore(lastSeenZsetKey, Double.NEGATIVE_INFINITY, cutoff.getEpochSecond());
        if (members == null || members.isEmpty()) {
            return Collections.emptyList();
        }
        List<UUID> stale = new ArrayList<>(members.size());
        for (String member : members) {
            try {
                stale.add(UUID.fromString(member));
            } catch (IllegalArgumentException ex) {
                log.warn("Removing malformed riderId from Redis last_seen: {}", member);
                redisTemplate.opsForZSet().remove(lastSeenZsetKey, member);
            }
        }
        return stale;
    }

    @Override
    public void removeRider(UUID riderId) {
        String member = riderId.toString();
        // Redis GEO keys are internally Sorted Sets, so ZREM removes a rider cleanly.
        redisTemplate.opsForGeo().remove(geoKey, member);
        redisTemplate.opsForZSet().remove(lastSeenZsetKey, member);
    }
}
