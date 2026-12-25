package com.tomato.live.tracking;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@RestController
@RequiredArgsConstructor
public class TrackingController {
    private final OrderLookup lookup;
    private final Set<Subscription> clients = ConcurrentHashMap.newKeySet();

    @GetMapping(value = "/api/orders/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Stream your order status, rider position and remaining ETA in seconds")
    @ApiResponse(responseCode = "200", description = "SSE order events. Location and ETA may be null.",
            content = @Content(mediaType = "text/event-stream", schema = @Schema(implementation = OrderLookup.Snapshot.class)))
    @SecurityRequirement(name = "bearerAuth")
    public SseEmitter track(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt, HttpServletResponse response) {
        UUID customer = UUID.fromString(jwt.getSubject());
        lookup.read(id,customer); // Reject forbidden access before committing the stream.
        response.setHeader("X-Accel-Buffering","no");
        response.setHeader("Cache-Control","no-store");
        var client = new Subscription(id,customer,jwt.getExpiresAt());
        client.emitter.onCompletion(() -> clients.remove(client));
        client.emitter.onTimeout(client::close);
        client.emitter.onError(error -> clients.remove(client));
        clients.add(client);
        client.refresh();
        return client.emitter;
    }

    void changed(String key) {
        for (var client : clients) {
            if (key.equals("order:" + client.order) || key.equals("rider:" + client.rider)) client.refresh();
        }
    }

    @EventListener(ContextClosedEvent.class)
    public void shutdown() {
        clients.forEach(Subscription::close);
    }

    @Scheduled(fixedDelay = 10000)
    public void refresh() {
        for (var client : clients) Thread.startVirtualThread(client::refresh);
    }

    @RequiredArgsConstructor
    private class Subscription {
        final UUID order;
        final UUID customer;
        final Instant expires;
        final SseEmitter emitter = new SseEmitter(0L);
        volatile UUID rider;

        synchronized void refresh() {
            if (!clients.contains(this)) return;
            if (!Instant.now().isBefore(expires)) {
                close();
                return;
            }
            try {
                var snapshot = lookup.read(order, customer);
                rider = snapshot.rider();
                emitter.send(SseEmitter.event().name("order").data(snapshot));
                if (snapshot.terminal()) close();
            } catch (IOException | RuntimeException ex) {
                close();
            }
        }

        void close() {
            if (clients.remove(this)) emitter.complete();
        }
    }
}
