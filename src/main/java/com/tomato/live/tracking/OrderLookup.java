package com.tomato.live.tracking;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.live.location.RiderLocationService;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.order.PaymentStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static com.tomato.live.order.OrderStatus.*;
import static org.springframework.http.HttpStatus.FORBIDDEN;
import static org.springframework.http.HttpStatus.NOT_FOUND;

@Service
@RequiredArgsConstructor
public class OrderLookup {
    private final JdbcTemplate db;
    private final RiderLocationService locations;

    public record Position(double lat, double lng) {}
    public record Snapshot(UUID id, OrderStatus status, BigDecimal total,
                           @JsonProperty("payment_status") PaymentStatus payment,
                           @JsonProperty("rider_id") UUID rider,
                           @JsonProperty("rider_location") Position location,
                           @JsonProperty("eta_seconds") Long eta,
                           @JsonProperty("stage_since") Instant since) {
        public boolean terminal() { return status == DELIVERED || status == CANCELLED; }
    }

    private record Row(UUID customer, boolean active, OrderStatus status, BigDecimal total, PaymentStatus payment,
                       UUID rider, Position restaurant, Position destination, Instant since) {}

    public Snapshot read(UUID id, UUID customer) {
        var rows = db.query("""
                SELECT o.customer_id,u.is_active AND u.role='CUSTOMER',o.status,o.total,o.payment_status,o.rider_id,
                       r.latitude,r.longitude,o.delivery_latitude,o.delivery_longitude,
                       coalesce(CASE WHEN o.status='PLACED' THEN p.received_at END,
                                (SELECT changed_at FROM order_status_history WHERE order_id=o.id
                                 ORDER BY id DESC LIMIT 1),o.created_at)
                FROM orders o JOIN restaurants r ON r.id=o.restaurant_id JOIN users u ON u.id=o.customer_id
                LEFT JOIN payment_events p ON p.order_id=o.id
                WHERE o.id=?
                """, (rs, i) -> new Row(rs.getObject(1,UUID.class),rs.getBoolean(2),
                OrderStatus.valueOf(rs.getString(3)),rs.getBigDecimal(4),PaymentStatus.valueOf(rs.getString(5)),
                rs.getObject(6,UUID.class),new Position(rs.getDouble(7),rs.getDouble(8)),
                new Position(rs.getDouble(9),rs.getDouble(10)),rs.getTimestamp(11).toInstant()), id);
        if (rows.isEmpty()) throw new ResponseStatusException(NOT_FOUND);
        var order = rows.getFirst();
        if (!order.active || !order.customer.equals(customer)) throw new ResponseStatusException(FORBIDDEN);
        Position position = null;
        if (order.rider != null && (order.status == READY || order.status == PICKED_UP)) {
            try {
                var point = locations.current(order.rider);
                if (point != null) position = new Position(point.getY(), point.getX());
            } catch (DataAccessException unavailable) {
                // Order status is still authoritative when the location store is down.
            }
        }
        return new Snapshot(id, order.status, order.total, order.payment, order.rider,
                position, estimate(order,position), order.since);
    }

    private Long estimate(Row order, Position rider) {
        if (order.status == DELIVERED) return 0L;
        if (order.status == CANCELLED || order.payment == PaymentStatus.PENDING) return null;
        if (order.rider != null && rider == null) return null;
        if (order.status == PICKED_UP) return travel(rider,order.destination);
        long elapsed = Math.max(0,Duration.between(order.since,Instant.now()).toSeconds());
        long prep = switch (order.status) {
            case PLACED -> 1200;
            case ACCEPTED -> 900;
            default -> 0;
        };
        long pickup = rider == null ? 300 : travel(rider,order.restaurant);
        return Math.max(0,prep-elapsed) + pickup + travel(order.restaurant,order.destination);
    }

    // Great-circle distance in metres, 25% road allowance and 20 km/h average speed.
    private long travel(Position from, Position to) {
        double lat = Math.toRadians(to.lat - from.lat);
        double lng = Math.toRadians(to.lng - from.lng);
        double a = Math.pow(Math.sin(lat/2),2) + Math.cos(Math.toRadians(from.lat))
                * Math.cos(Math.toRadians(to.lat)) * Math.pow(Math.sin(lng/2),2);
        double metres = 12_742_000 * Math.asin(Math.sqrt(Math.min(1,a)));
        return Math.max(1, (long)Math.ceil(metres * 1.25 * 3.6 / 20));
    }
}
