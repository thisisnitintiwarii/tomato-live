package com.tomato.live.order;

import com.tomato.live.tracking.TrackingSignal;
import org.springframework.context.ApplicationEventPublisher;
import com.tomato.live.restaurant.RestaurantRepository;
import com.tomato.live.rider.RiderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.springframework.http.HttpStatus.*;

@Service
@RequiredArgsConstructor
public class OrderService {
    private final ApplicationEventPublisher events;
    private final OrderRepository orders;
    private final RestaurantRepository restaurants;
    private final RiderRepository riders;
    private final JdbcTemplate sql;

    public record Ready(UUID orderId) {}
    public record Creation(OrderResponse response, boolean created) {}

    @Transactional
    public Creation create(UUID customer, String key, CreateOrderRequest request) {
        if (key.isBlank() || key.length() > 128 || key.contains(",")) throw new ResponseStatusException(BAD_REQUEST);
        BigDecimal total = BigDecimal.ZERO;
        for (var item : request.items()) {
            total = total.add(item.unitPrice().multiply(BigDecimal.valueOf(item.quantity())));
        }
        if (total.compareTo(new BigDecimal("10000000000")) >= 0) throw new ResponseStatusException(BAD_REQUEST);

        String hash = fingerprint(request);
        var existing = orders.findByCustomerIdAndIdempotencyKey(customer, key);
        if (existing.isPresent()) return replay(existing.get(), hash);
        if (!restaurants.existsById(request.restaurantId())) throw new ResponseStatusException(NOT_FOUND);

        UUID id = UUID.randomUUID();
        // A competing insert can win after the lookup. PostgreSQL arbitrates the race.
        int inserted = sql.update("""
                INSERT INTO orders(id,customer_id,restaurant_id,total,delivery_latitude,delivery_longitude,
                                   idempotency_key,request_hash)
                VALUES (?,?,?,?,?,?,?,?) ON CONFLICT (customer_id,idempotency_key) DO NOTHING
                """, id, customer, request.restaurantId(), total, request.deliveryLocation().lat(),
                request.deliveryLocation().lng(), key, hash);
        if (inserted == 0) {
            return replay(orders.findByCustomerIdAndIdempotencyKey(customer, key).orElseThrow(), hash);
        }
        sql.batchUpdate("INSERT INTO order_items(order_id,name,quantity,unit_price) VALUES (?,?,?,?)",
                request.items(), 50, (statement, item) -> {
                    statement.setObject(1, id);
                    statement.setString(2, item.name());
                    statement.setInt(3, item.quantity());
                    statement.setBigDecimal(4, item.unitPrice());
                });
        history(id, null, OrderStatus.PLACED, customer);
        return new Creation(new OrderResponse(id, OrderStatus.PLACED, total.setScale(2)), true);
    }

    private Creation replay(Order order, String hash) {
        if (!hash.equals(order.getRequestHash())) {
            throw new ResponseStatusException(CONFLICT, "Idempotency key already used for another request");
        }
        return new Creation(OrderResponse.of(order), false);
    }

    // Fixed field order, normalized decimal values and length-prefixed names avoid ambiguous input.
    private String fingerprint(CreateOrderRequest request) {
        var text = new StringBuilder(request.restaurantId().toString())
                .append('|').append(request.deliveryLocation().lat().setScale(6))
                .append('|').append(request.deliveryLocation().lng().setScale(6));
        for (var item : request.items()) {
            text.append('|').append(item.name().length()).append(':').append(item.name())
                    .append('|').append(item.quantity()).append('|').append(item.unitPrice().setScale(2));
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public OrderResponse get(UUID id, OrderActor actor) {
        var order = orders.findById(id).orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        if (!actor.canRead(order)) throw new ResponseStatusException(FORBIDDEN);
        return OrderResponse.of(order);
    }

    @Transactional
    public OrderResponse change(UUID id, OrderActor actor, OrderStatus target) {
        var order = orders.findForUpdateById(id).orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        OrderStateMachine.check(order, actor, target);
        if (target == OrderStatus.DELIVERED) {
            riders.findForUpdateById(actor.id()).orElseThrow().releaseOrder();
        }
        history(id, order.getStatus(), target, actor.id());
        order.transition(target);
        if (target == OrderStatus.READY) events.publishEvent(new Ready(id));
        events.publishEvent(TrackingSignal.order(id));
        return OrderResponse.of(order);
    }

    private void history(UUID order, OrderStatus previous, OrderStatus next, UUID actor) {
        sql.update("""
                INSERT INTO order_status_history(order_id,previous_status,new_status,changed_by)
                VALUES (?,?,?,?)
                """, order, previous == null ? null : previous.name(), next.name(), actor);
    }
}
