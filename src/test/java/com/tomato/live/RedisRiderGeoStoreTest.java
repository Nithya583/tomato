package com.tomato.live;

import com.tomato.live.common.config.TomatoProperties;
import com.tomato.live.rider.NearbyRider;
import com.tomato.live.rider.RedisRiderGeoStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.GeoOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RedisRiderGeoStoreTest {

    @Mock StringRedisTemplate redisTemplate;
    @Mock GeoOperations<String, String> geoOps;
    @Mock ZSetOperations<String, String> zsetOps;

    private RedisRiderGeoStore store;

    @BeforeEach
    void setUp() {
        TomatoProperties props = new TomatoProperties();
        store = new RedisRiderGeoStore(redisTemplate, props);
    }

    @Test
    void recordLocationUsesLongitudeFirstAndUpdatesHeartbeatZset() {
        when(redisTemplate.opsForGeo()).thenReturn(geoOps);
        when(redisTemplate.opsForZSet()).thenReturn(zsetOps);

        UUID riderId = UUID.randomUUID();
        Instant ts = Instant.ofEpochSecond(1_700_000_000L);
        store.recordLocation(riderId, 13.0827, 80.2707, ts);

        ArgumentCaptor<Point> pointCaptor = ArgumentCaptor.forClass(Point.class);
        verify(geoOps).add(eq("riders:geo"), pointCaptor.capture(), eq(riderId.toString()));
        // Redis GEO requires X = longitude, Y = latitude
        assertThat(pointCaptor.getValue().getX()).isEqualTo(80.2707);
        assertThat(pointCaptor.getValue().getY()).isEqualTo(13.0827);

        verify(zsetOps).add("riders:last_seen", riderId.toString(), 1_700_000_000.0);
    }

    @Test
    void findNearestRidersReturnsMetersInAscendingOrder() {
        when(redisTemplate.opsForGeo()).thenReturn(geoOps);
        UUID nearId = UUID.randomUUID();
        UUID farId = UUID.randomUUID();

        var r1 = new GeoResult<>(
                new RedisGeoCommands.GeoLocation<>(nearId.toString(), new Point(80.271, 13.083)),
                new Distance(0.45, Metrics.KILOMETERS)
        );
        var r2 = new GeoResult<>(
                new RedisGeoCommands.GeoLocation<>(farId.toString(), new Point(80.290, 13.095)),
                new Distance(2.30, Metrics.KILOMETERS)
        );
        when(geoOps.radius(eq("riders:geo"), any(Circle.class), any(RedisGeoCommands.GeoRadiusCommandArgs.class)))
                .thenReturn(new GeoResults<>(List.of(r1, r2)));

        List<NearbyRider> results = store.findNearestRiders(13.0827, 80.2707, 5.0, 10);
        assertThat(results).containsExactly(
                new NearbyRider(nearId, 450.0),
                new NearbyRider(farId, 2300.0)
        );
    }

    @Test
    void findStaleRiderIdsAndRemoveRiderWork() {
        when(redisTemplate.opsForGeo()).thenReturn(geoOps);
        when(redisTemplate.opsForZSet()).thenReturn(zsetOps);

        UUID staleId = UUID.randomUUID();
        Instant cutoff = Instant.ofEpochSecond(1_700_000_000L);
        when(zsetOps.rangeByScore("riders:last_seen", Double.NEGATIVE_INFINITY, 1_700_000_000.0))
                .thenReturn(Set.of(staleId.toString()));

        assertThat(store.findStaleRiderIds(cutoff)).containsExactly(staleId);

        store.removeRider(staleId);
        verify(geoOps).remove("riders:geo", staleId.toString());
        verify(zsetOps).remove("riders:last_seen", staleId.toString());
    }
}
