package com.tomato.live.support;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.order.PaymentStatus;
import com.tomato.live.tracking.OrderLookup;
import com.tomato.live.tracking.OrderLookup.Snapshot;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class SupportService {
    private final GeminiRouter router;
    private final OrderLookup orders;

    public record Answer(String answer, OrderStatus status, @JsonProperty("eta_seconds") Long eta,
                         @JsonProperty("delay_reason") String reason, @JsonProperty("rider_location") OrderLookup.Position location, String source) {}

    public Answer ask(UUID customer, UUID id, String question) {
        var initial = orders.read(id, customer);
        var choice = router.select(question);
        // Reload after an external call so a transition during the request is reflected.
        Snapshot order = choice.gemini() ? orders.read(id, customer) : initial;
        long minutes = Math.max(0, Duration.between(order.since(), Instant.now()).toMinutes());
        String reason = classify(order, minutes);
        String answer = switch (choice.tool()) {
            case STATUS -> status(order);
            case DELAY -> explainDelay(order, minutes, reason);
        };
        if (order.eta() != null && !order.terminal()) {
            answer += " Estimated delivery in about " + ((order.eta()+59)/60) + " minutes.";
        }
        return new Answer(answer,order.status(),order.eta(),reason,order.location(),choice.gemini() ? "gemini" : "local");
    }

    private String status(Snapshot order) {
        return switch (order.status()) {
            case PLACED -> order.payment() == PaymentStatus.PENDING
                    ? "Your order is placed and awaiting payment confirmation."
                    : "Payment is confirmed. The restaurant has not accepted the order yet.";
            case ACCEPTED -> "The restaurant has accepted your order. It has not been marked ready yet.";
            case READY -> order.rider() == null ? "Your order is ready and waiting for a rider."
                    : "Your order is ready. A rider is assigned and pickup is pending.";
            case PICKED_UP -> "The rider has collected your order and is on the way.";
            case DELIVERED -> "Your order has been delivered.";
            case CANCELLED -> "Your order was cancelled.";
        };
    }

    // These are operational stage thresholds. They cannot establish traffic or restaurant root causes.
    private String classify(Snapshot order, long minutes) {
        if (order.terminal()) return "NONE";
        if (order.rider() != null && order.location() == null) return "LOCATION_UNAVAILABLE";
        return switch (order.status()) {
            case PLACED -> order.payment() == PaymentStatus.PENDING ? "PAYMENT_PENDING"
                    : minutes >= 5 ? "RESTAURANT_ACCEPTANCE" : "NONE";
            case ACCEPTED -> minutes >= 15 ? "PREPARATION" : "NONE";
            case READY -> minutes < 5 ? "NONE" : order.rider() == null ? "DISPATCH" : "PICKUP";
            case PICKED_UP -> minutes >= 30 ? "IN_TRANSIT" : "NONE";
            default -> "NONE";
        };
    }

    private String explainDelay(Snapshot order, long minutes, String reason) {
        if (order.terminal()) return status(order);
        String detail = switch (reason) {
            case "NONE" -> "No delay threshold has been reached for this stage.";
            case "LOCATION_UNAVAILABLE" -> "There is no fresh rider location to confirm progress.";
            case "PAYMENT_PENDING" -> "The restaurant can accept only after payment succeeds.";
            default -> "This stage has reached its usual time limit. No further cause is confirmed.";
        };
        return status(order) + " Time in this stage: " + minutes + " min. " + detail;
    }
}
