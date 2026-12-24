package com.tomato.live.dispatch;

import com.tomato.live.tracking.TrackingSignal;
import org.springframework.context.ApplicationEventPublisher;
import com.tomato.live.dispatch.DispatchController.Offer;
import com.tomato.live.location.RiderLocationService;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderResponse;
import com.tomato.live.restaurant.RestaurantRepository;
import com.tomato.live.rider.RiderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.geo.Point;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

import static org.springframework.http.HttpStatus.*;

@Service
@RequiredArgsConstructor
public class DispatchService {
    private final ApplicationEventPublisher events;
    private final OrderRepository orders;
    private final RiderRepository riders;
    private final RestaurantRepository restaurants;
    private final RiderLocationService locations;
    private final JdbcTemplate sql;

    @Value("${tomato.dispatch.radius-meters}")
    private double radius;

    public List<Offer> offers(UUID rider) {
        return sql.query("""
                SELECT id, order_id FROM rider_offers
                WHERE rider_id=? AND status='PENDING' AND expires_at > clock_timestamp()
                ORDER BY expires_at
                """, (rs, i) -> new Offer(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)), rider);
    }

    @Transactional
    public void dispatch(UUID id) {
        var order = orders.findForUpdateById(id).orElse(null);
        if (order == null || !order.awaitsRider()) return;
        sql.update("""
                UPDATE rider_offers SET status='EXPIRED'
                WHERE order_id=? AND status='PENDING' AND expires_at <= clock_timestamp()
                """, id);
        if (Boolean.TRUE.equals(sql.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM rider_offers WHERE order_id=? AND status='PENDING')
                """, Boolean.class, id))) return;

        var shop = restaurants.findById(order.getRestaurantId()).orElseThrow();
        Point center = new Point(shop.getLongitude().doubleValue(), shop.getLatitude().doubleValue());
        List<UUID> nearby = locations.nearbyOnline(center, radius);
        if (nearby.isEmpty()) return;

        // Preserve GEO distance order among untried riders. Once exhausted, rotate oldest offers first.
        var candidates = sql.query("""
                SELECT r.id FROM unnest(?::uuid[]) WITH ORDINALITY AS near(id, rank)
                JOIN riders r ON r.id = near.id
                JOIN users u ON u.id = r.id AND u.is_active
                WHERE r.active_orders + (SELECT count(*) FROM rider_offers p
                    WHERE p.rider_id=r.id AND p.status='PENDING' AND p.expires_at > clock_timestamp()) < r.capacity
                ORDER BY (SELECT max(o.created_at) FROM rider_offers o WHERE o.order_id=? AND o.rider_id=r.id)
                    NULLS FIRST, near.rank
                LIMIT 1 FOR UPDATE OF r SKIP LOCKED
                """, ps -> {
                    ps.setArray(1, ps.getConnection().createArrayOf("uuid", nearby.toArray()));
                    ps.setObject(2, id);
                }, (rs, i) -> rs.getObject(1, UUID.class));
        if (candidates.isEmpty()) return;

        // Refresh pending count after acquiring the rider lock, in a new READ COMMITTED snapshot.
        UUID rider = candidates.getFirst();
        if (!locations.online(rider)) return;
        var deadlines = sql.query("""
                INSERT INTO rider_offers(order_id, rider_id)
                SELECT ?, id FROM riders r WHERE id=? AND active_orders +
                    (SELECT count(*) FROM rider_offers WHERE rider_id=r.id AND status='PENDING'
                     AND expires_at > clock_timestamp()) < capacity
                RETURNING expires_at
                """, (rs, i) -> rs.getTimestamp(1).toInstant(), id, rider);
        if (!deadlines.isEmpty()) order.retryAt(deadlines.getFirst());
    }

    @Transactional
    public OrderResponse accept(UUID riderId, UUID offerId) {
        var ids = sql.query("SELECT order_id FROM rider_offers WHERE id=? AND rider_id=?",
                (rs, i) -> rs.getObject(1, UUID.class), offerId, riderId);
        if (ids.isEmpty()) throw new ResponseStatusException(NOT_FOUND);

        // Always lock the order before the rider, including on delivery.
        var order = orders.findForUpdateById(ids.getFirst()).orElseThrow();
        if (!order.awaitsRider()) throw new ResponseStatusException(CONFLICT, "Order already assigned");
        var rider = riders.findForUpdateById(riderId).orElseThrow();
        if (!rider.hasCapacity() || !locations.online(riderId)) {
            throw new ResponseStatusException(CONFLICT, "Rider unavailable");
        }
        // clock_timestamp() includes time spent waiting for either lock.
        int claimed = sql.update("""
                UPDATE rider_offers SET status='ACCEPTED'
                WHERE id=? AND rider_id=? AND status='PENDING' AND expires_at > clock_timestamp()
                """, offerId, riderId);
        if (claimed != 1) throw new ResponseStatusException(CONFLICT, "Offer expired or inactive");
        rider.assignOrder();
        order.assign(riderId);
        events.publishEvent(TrackingSignal.order(order.getId()));
        return OrderResponse.of(order);
    }
}
