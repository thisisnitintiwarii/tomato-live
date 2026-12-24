package com.tomato.live.order;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/orders")
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class OrderController {
    private final OrderService service;

    @PostMapping
    @Operation(summary = "Create a customer order", description = "Reuse the same key and items for retries. Changed payloads return 409.")
    @ApiResponse(responseCode = "201", description = "Order placed", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "200", description = "Existing order", useReturnTypeSchema = true)
    public ResponseEntity<OrderResponse> create(@AuthenticationPrincipal Jwt jwt,
            @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody CreateOrderRequest request) {
        var result = service.create(UUID.fromString(jwt.getSubject()), key, request);
        return ResponseEntity.status(result.created() ? 201 : 200).body(result.response());
    }

    @GetMapping("/{id}")
    @Operation(summary = "Read an order as its customer, restaurant, assigned rider or admin")
    public OrderResponse get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return service.get(id, OrderActor.from(jwt));
    }

    public record UpdateOrderStatusRequest(@NotNull OrderStatus status) {}

    @PostMapping("/{id}/status")
    @Operation(summary = "Advance or cancel an order", description = "Restaurant acceptance requires verified payment.")
    public OrderResponse change(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt,
                                @Valid @RequestBody UpdateOrderStatusRequest request) {
        return service.change(id, OrderActor.from(jwt), request.status());
    }
}
