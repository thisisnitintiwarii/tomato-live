package com.tomato.live.payment;

import com.tomato.live.tracking.TrackingSignal;
import org.springframework.context.ApplicationEventPublisher;
import com.tomato.live.order.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.springframework.http.HttpStatus.*;

@Service
public class PaymentService {
    private final ApplicationEventPublisher events;
    private static final Pattern HEADER = Pattern.compile("t=([0-9]{1,12}),v1=([0-9a-fA-F]{64})");
    private final String secret;
    private final ObjectMapper mapper;
    private final OrderRepository orders;
    private final JdbcTemplate db;

    public PaymentService(@Value("${tomato.payment-secret}") String secret, ObjectMapper mapper,
                          OrderRepository orders, JdbcTemplate db, ApplicationEventPublisher events) {
        this.events = events;
        this.secret = secret;
        this.mapper = mapper;
        this.orders = orders;
        this.db = db;
    }

    private void verify(String signature, byte[] raw) {
        if (secret.isBlank()) throw new ResponseStatusException(SERVICE_UNAVAILABLE);
        var match = HEADER.matcher(signature == null ? "" : signature);
        if (!match.matches()) throw new ResponseStatusException(UNAUTHORIZED);
        String timestamp = match.group(1);
        if (Math.abs(Instant.now().getEpochSecond() - Long.parseLong(timestamp)) > 300) {
            throw new ResponseStatusException(UNAUTHORIZED);
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(UTF_8));
            if (!MessageDigest.isEqual(mac.doFinal(raw), HexFormat.of().parseHex(match.group(2)))) {
                throw new ResponseStatusException(UNAUTHORIZED);
            }
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Payment verification unavailable", ex);
        }
    }

    @Transactional
    public void receive(String signature, byte[] raw) {
        verify(signature, raw);
        PaymentController.Event event;
        try {
            var json = mapper.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(raw);
            if (!json.path("id").isString() || !json.at("/data/amount").isNumber()) {
                throw new ResponseStatusException(BAD_REQUEST);
            }
            event = mapper.treeToValue(json, PaymentController.Event.class);
        } catch (JacksonException ex) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
        if (event.id().isBlank() || event.id().length() > 255 || !"payment.succeeded".equals(event.type())
                || event.data().orderId() == null || event.data().amount().signum() <= 0) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
        var order = orders.findForUpdateById(event.data().orderId())
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        if (order.getTotal().compareTo(event.data().amount()) != 0) {
            throw new ResponseStatusException(CONFLICT, "Payment amount mismatch");
        }
        if (order.getStatus() != OrderStatus.PLACED || order.getPaymentStatus() != PaymentStatus.PENDING) {
            throw new ResponseStatusException(CONFLICT, "Order cannot receive payment");
        }
        int inserted = db.update("""
                INSERT INTO payment_events(event_id,order_id,amount) VALUES (?,?,?) ON CONFLICT DO NOTHING
                """, event.id(), order.getId(), order.getTotal());
        if (inserted == 0) throw new ResponseStatusException(CONFLICT, "Duplicate payment event");
        order.confirmPayment();
        events.publishEvent(TrackingSignal.order(order.getId()));
    }
}
