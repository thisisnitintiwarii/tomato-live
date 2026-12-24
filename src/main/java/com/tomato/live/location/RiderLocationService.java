package com.tomato.live.location;

import lombok.RequiredArgsConstructor;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoSearchCommandArgs;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.IntStream;

import static java.nio.charset.StandardCharsets.UTF_8;

@Service
@RequiredArgsConstructor
public class RiderLocationService {
    public static final double MAX_LATITUDE = 85.05112878;
    private static final String GEO = "tomato:riders:geo";
    private static final String HEARTBEAT = "tomato:riders:heartbeat:";
    private final StringRedisTemplate redis;

    public void update(Map<UUID, Point> locations) {
        if (locations.isEmpty()) return;
        Map<byte[], Point> members = new HashMap<>();
        locations.forEach((id, point) -> {
            if (!Double.isFinite(point.getY()) || Math.abs(point.getY()) > MAX_LATITUDE
                    || !Double.isFinite(point.getX()) || Math.abs(point.getX()) > 180) {
                throw new IllegalArgumentException("Invalid GEO coordinates");
            }
            members.put(id.toString().getBytes(UTF_8), point);
        });
        redis.executePipelined((RedisCallback<Object>) connection -> {
            connection.geoCommands().geoAdd(GEO.getBytes(UTF_8), members);
            for (UUID id : locations.keySet()) {
                connection.stringCommands().setEx((HEARTBEAT + id).getBytes(UTF_8), 60, "1".getBytes(UTF_8));
            }
            return null;
        });
    }

    public List<UUID> nearbyOnline(Point center, double radiusMeters) {
        var results = redis.opsForGeo().search(GEO, GeoReference.fromCoordinate(center),
                new Distance(radiusMeters / 1000, Metrics.KILOMETERS),
                GeoSearchCommandArgs.newGeoSearchArgs().sortAscending());
        var ids = results.getContent().stream().map(result -> result.getContent().getName()).toList();
        if (ids.isEmpty()) return List.of();
        // GEO members do not expire individually. Filter all candidates before applying any limit.
        var beats = redis.opsForValue().multiGet(ids.stream().map(id -> HEARTBEAT + id).toList());
        return IntStream.range(0, ids.size()).filter(i -> beats.get(i) != null)
                .mapToObj(i -> UUID.fromString(ids.get(i))).toList();
    }

    public Point current(UUID id) {
        if (!online(id)) return null;
        var points = redis.opsForGeo().position(GEO, id.toString());
        return points.isEmpty() ? null : points.getFirst();
    }

    public boolean online(UUID id) {
        return redis.hasKey(HEARTBEAT + id);
    }

    public void remove(Collection<UUID> ids) {
        redis.delete(ids.stream().map(id -> HEARTBEAT + id).toList());
        redis.opsForGeo().remove(GEO, ids.stream().map(UUID::toString).toArray(String[]::new));
    }
}
