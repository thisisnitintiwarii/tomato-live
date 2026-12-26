package com.tomato.live.dispatch;

import com.tomato.live.order.OrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.event.TransactionalEventListener;
import java.util.concurrent.atomic.AtomicBoolean;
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

    // Scan on startup. Once idle, do no network polling until a committed READY transition.
    private final AtomicBoolean active = new AtomicBoolean(true);

    @TransactionalEventListener
    public void wake(OrderService.Ready ready) {
        active.set(true);
    }

    // Safety sweep for a missed wake-up, including handover between deployments.
    @Scheduled(fixedDelay = 1800000, initialDelay = 1800000)
    public void recover() {
        active.set(true);
    }

    @Scheduled(fixedDelayString = "${tomato.dispatch.poll-ms}")
    public void tick() {
        if (!active.getAndSet(false)) return;
        try {
            publish();
            consume();
            // Never clear a concurrent wake-up. Keep checking while any offer might expire.
            if (Boolean.TRUE.equals(sql.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM orders WHERE status='READY' AND rider_id IS NULL)
                    """, Boolean.class))) active.set(true);
        } catch (RuntimeException ex) {
            active.set(true);
            throw ex;
        }
    }

    // READY itself is the durable work record. A lost publish or empty search is retried after five seconds.
    // V4 added a nullable deadline. An unassigned READY row without one is due immediately.
    public void publish() {
        var ids = sql.query("""
                UPDATE orders SET next_dispatch_at = clock_timestamp() + interval '5 seconds'
                WHERE id IN (SELECT id FROM orders WHERE status='READY' AND rider_id IS NULL
                    AND (next_dispatch_at IS NULL OR next_dispatch_at <= now())
                    ORDER BY next_dispatch_at NULLS FIRST LIMIT 100 FOR UPDATE SKIP LOCKED)
                RETURNING id
                """, (rs, i) -> rs.getObject(1, UUID.class));
        for (UUID id : ids) redis.opsForStream().add(STREAM, Map.of("order", id.toString()));
    }

    // Multiple workers may read the same entry. Dispatch serializes on the order and ignores duplicates.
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
