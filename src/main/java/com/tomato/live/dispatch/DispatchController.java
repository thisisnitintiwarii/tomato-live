package com.tomato.live.dispatch;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.live.order.OrderResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/riders/{id}/offers")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
public class DispatchController {
    private final DispatchService dispatch;

    public record Offer(@JsonProperty("offer_id") UUID offerId, @JsonProperty("order_id") UUID orderId) {}
    public record Offers(List<Offer> offers) {}

    @GetMapping
    @Operation(summary = "List your unexpired offers")
    public Offers list(@PathVariable UUID id) {
        return new Offers(dispatch.offers(id));
    }

    @PostMapping("/{offerId}/accept")
    @Operation(summary = "Accept your offer within 30 seconds", description = "An expired or unavailable offer returns 409.")
    public OrderResponse accept(@PathVariable UUID id, @PathVariable UUID offerId) {
        return dispatch.accept(id, offerId);
    }
}
