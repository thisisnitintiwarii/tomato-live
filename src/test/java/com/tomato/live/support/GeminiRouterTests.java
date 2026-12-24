package com.tomato.live.support;

import com.sun.net.httpserver.HttpServer;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.order.PaymentStatus;
import com.tomato.live.tracking.OrderLookup;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GeminiRouterTests {
    @Test
    void geminiSelectsALocalToolWithoutSupplyingOrderFacts() throws Exception {
        var json = JsonMapper.builder().build();
        var sent = new AtomicReference<String>();
        var response = new AtomicReference<>("""
                {"candidates":[{"content":{"parts":[{"text":"Already DELIVERED"},
                  {"functionCall":{"name":"explain_delay","args":{}}}]}}]}
                """);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange -> {
            sent.set(new String(exchange.getRequestBody().readAllBytes(), UTF_8));
            var bytes = response.get().getBytes(UTF_8);
            exchange.sendResponseHeaders(200,bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        });
        server.start();
        try {
            var router = new GeminiRouter(json, UUID.randomUUID().toString(),
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
            var lookup = mock(OrderLookup.class);
            UUID order = UUID.randomUUID(), customer = UUID.randomUUID();
            when(lookup.read(order,customer)).thenReturn(new OrderLookup.Snapshot(order, OrderStatus.READY,
                    BigDecimal.TEN, PaymentStatus.PAID,null,null,600L, Instant.now().minusSeconds(600)));
            var service = new SupportService(router,lookup);
            var answer = service.ask(customer,order,"What is holding this up?");
            assertEquals("gemini",answer.source());
            assertEquals("DISPATCH",answer.reason());
            assertTrue(answer.answer().contains("Time in this stage"));
            assertFalse(answer.answer().contains("DELIVERED"));
            assertFalse(sent.get().contains(order.toString()));
            assertEquals(2,json.readTree(sent.get()).at("/tools/0/functionDeclarations").size());
            response.set("""
                    {"candidates":[{"content":{"parts":[{"functionCall":{"name":"update_order","args":{}}}]}}]}
                    """);
            assertEquals("local",service.ask(customer,order,"Where is my order?").source());
            response.set("invalid");
            assertEquals("local",service.ask(customer,order,"Where is my order?").source());
        } finally {
            server.stop(0);
        }
    }
}
