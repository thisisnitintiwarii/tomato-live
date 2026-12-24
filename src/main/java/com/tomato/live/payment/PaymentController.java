package com.tomato.live.payment;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class PaymentController {
    private final PaymentService payments;

    public record Event(String id, @Schema(example = "payment.succeeded") String type, Data data) {}
    public record Data(@JsonProperty("order_id") UUID orderId, @Schema(example = "450") BigDecimal amount) {}

    @PostMapping("/api/payments/webhook")
    @Operation(summary = "Confirm a signed provider payment",
            description = "X-Signature must contain t=<unix seconds>,v1=<hex HMAC-SHA256>. Sign timestamp, dot and exact body bytes.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = Event.class))))
    public void receive(@RequestHeader(value = "X-Signature", required = false) String signature,
                        @RequestBody byte[] body) {
        payments.receive(signature, body);
    }
}
