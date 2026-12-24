package com.tomato.live.support;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Component
public class GeminiRouter {
    enum Tool { STATUS, DELAY }
    record Choice(Tool tool, boolean gemini) {}

    private final ObjectMapper json;
    private final String key;
    private final URI endpoint;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    @Autowired
    public GeminiRouter(ObjectMapper json, @Value("${tomato.gemini.key}") String key,
                        @Value("${tomato.gemini.model}") String model) {
        this(json,key,URI.create("https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent"));
    }

    GeminiRouter(ObjectMapper json, String key, URI endpoint) {
        this.json = json;
        this.key = key;
        this.endpoint = endpoint;
    }

    Choice select(String question) {
        if (!key.isBlank()) {
            try {
                var tool = requestTool(question);
                if (tool != null) return new Choice(tool,true);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException unavailable) {
                // Do not log provider payloads or user questions. Use the same local tools.
            }
        }
        String lower = question.toLowerCase(Locale.ROOT);
        boolean delay = lower.contains("late") || lower.contains("delay") || lower.contains("taking so long");
        return new Choice(delay ? Tool.DELAY : Tool.STATUS,false);
    }

    private Tool requestTool(String question) throws IOException, InterruptedException {
        // Neither function accepts an order ID. Only the authenticated server chooses the record.
        var declarations = List.of(
                Map.of("name","get_order_status","description","Find the current order stage, rider location and ETA."),
                Map.of("name","explain_delay","description","Explain late orders or long waits using recorded timing."));
        var body = Map.of("contents",List.of(Map.of("role","user","parts",List.of(Map.of("text",question)))),
                "tools",List.of(Map.of("functionDeclarations",declarations)),
                "toolConfig",Map.of("functionCallingConfig",Map.of("mode","ANY")));
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(5))
                .header("x-goog-api-key",key).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
        var result = client.send(request,HttpResponse.BodyHandlers.ofByteArray());
        if (result.statusCode() != 200) return null;
        for (var part : json.readTree(result.body()).at("/candidates/0/content/parts")) {
            var call = part.path("functionCall");
            if (!call.path("args").isEmpty()) continue;
            if (!call.path("name").isString()) continue;
            return switch (call.get("name").asString()) {
                case "get_order_status" -> Tool.STATUS;
                case "explain_delay" -> Tool.DELAY;
                default -> null;
            };
        }
        return null;
    }
}
