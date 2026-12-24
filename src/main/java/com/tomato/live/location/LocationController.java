package com.tomato.live.location;

import com.tomato.live.tracking.TrackingSignal;
import org.springframework.context.ApplicationEventPublisher;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.data.geo.Point;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
public class LocationController {
    private final ApplicationEventPublisher events;
    private final RiderLocationService locations;

    public record Ping(@Schema(example = "12.9716") @NotNull @DecimalMin("-85.05112878") @DecimalMax("85.05112878") BigDecimal lat,
                       @Schema(example = "77.5946") @NotNull @DecimalMin("-180") @DecimalMax("180") BigDecimal lng) {}

    @PostMapping("/api/riders/{id}/location")
    @Operation(summary = "Refresh your rider location every five seconds", description = "Offline after 60 seconds without a ping.")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void ping(@PathVariable UUID id, @RequestBody @Valid Ping ping) {
        try {
            locations.update(Map.of(id, new Point(ping.lng().doubleValue(), ping.lat().doubleValue())));
            events.publishEvent(TrackingSignal.rider(id));
        } catch (DataAccessException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Location store unavailable", e);
        }
    }
}
