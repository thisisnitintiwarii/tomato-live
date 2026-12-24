package com.tomato.live.dispatch;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.Limit;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

@Component
@EnableScheduling
@RequiredArgsConstructor
@Slf4j
public class DispatchQueue {
    private static final String STREAM = "tomato:dispatch";
    private final JdbcTemplate sql;
    private final StringRedisTemplate redis;
    private final DispatchService service;

    // READY itself is the durable work record. A lost publish or empty search is retried after five seconds.
    @Scheduled(fixedDelayString = "${tomato.dispatch.poll-ms}")
    public void publish() {
        var ids = sql.query("""
                UPDATE orders SET next_dispatch_at = clock_timestamp() + interval '5 seconds'
                WHERE id IN (SELECT id FROM orders WHERE status='READY' AND rider_id IS NULL
                    AND next_dispatch_at <= now() ORDER BY next_dispatch_at LIMIT 100 FOR UPDATE SKIP LOCKED)
                RETURNING id
                """, (rs, i) -> rs.getObject(1, UUID.class));
        for (UUID id : ids) redis.opsForStream().add(STREAM, Map.of("order", id.toString()));
    }

    // Multiple workers may read the same entry. Dispatch serializes on the order and ignores duplicates.
    @Scheduled(fixedDelayString = "${tomato.dispatch.poll-ms}")
    public void consume() {
        var stream = redis.<String, String>opsForStream();
        var entries = stream.range(STREAM, Range.unbounded(), Limit.limit().count(100));
        for (var entry : entries) {
            try {
                service.dispatch(UUID.fromString(entry.getValue().get("order")));
            } catch (RuntimeException ex) {
                log.warn("Dispatch attempt {} failed, PostgreSQL will retry", entry.getId(), ex);
            }
            stream.delete(STREAM, entry.getId());
        }
    }
}
