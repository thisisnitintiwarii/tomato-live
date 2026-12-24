package com.tomato.live.support;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class SupportController {
    private final SupportService service;

    public record Question(@JsonProperty("order_id") @NotNull UUID orderId,
                           @Schema(example = "Why is my order late?") @NotBlank @Size(max = 1000) String question) {}

    @PostMapping("/api/support/ask")
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "Ask about your order status, ETA or delay",
            description = "Gemini selects a read-only tool. Local routing is used if Gemini is unavailable.")
    public SupportService.Answer ask(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Question request) {
        return service.ask(UUID.fromString(jwt.getSubject()),request.orderId(),request.question());
    }
}
