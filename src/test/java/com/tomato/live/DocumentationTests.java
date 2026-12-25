package com.tomato.live;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "tomato.evaluation.enabled=true")
@Import(TestcontainersConfiguration.class)
class DocumentationTests {
    @LocalServerPort int port;
    @Autowired ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private String get(String path) throws Exception {
        var result = http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, result.statusCode(), path);
        return result.body();
    }

    @Test
    void publicRootRedirectsAndHealthIsMinimal() throws Exception {
        var result = HttpClient.newHttpClient().send(HttpRequest.newBuilder(uri("/")).GET().build(),
                HttpResponse.BodyHandlers.discarding());
        assertEquals(302, result.statusCode());
        assertEquals(uri("/docs"), uri("/").resolve(result.headers().firstValue("location").orElseThrow()));
        var health = mapper.readTree(get("/actuator/health"));
        fields(health, "status");
        assertEquals("UP", health.get("status").asString());
    }

    @Test
    void publicUiAndResources() throws Exception {
        String page = get("/docs");
        assertTrue(page.contains("swagger-ui-bundle.js"));
        assertTrue(page.contains("swagger-ui.css"));
        assertTrue(get("/swagger-ui/swagger-ui-bundle.js").contains("SwaggerUIBundle"));
        assertTrue(get("/swagger-ui/swagger-ui.css").contains(".swagger-ui"));
        assertTrue(get("/swagger-ui/swagger-initializer.js").contains("/v3/api-docs/swagger-config"));
        assertEquals("/v3/api-docs", mapper.readTree(get("/v3/api-docs/swagger-config")).get("url").asString());
    }

    @Test
    void specMatchesEnabledPublicContract() throws Exception {
        var spec = mapper.readTree(get("/v3/api-docs"));
        assertEquals("Tomato Live", spec.at("/info/title").asString());
        assertEquals("1.0.0", spec.at("/info/version").asString());
        var scheme = spec.at("/components/securitySchemes/bearerAuth");
        assertEquals("http", scheme.get("type").asString());
        assertEquals("bearer", scheme.get("scheme").asString());
        assertEquals("JWT", scheme.get("bearerFormat").asString());
        assertTrue(spec.path("security").isEmpty());
        var paths = spec.get("paths");
        fields(paths, "/api/auth/login", "/api/eval/actors", "/actuator/health",
                "/api/payments/webhook", "/api/orders/{id}/track", "/api/support/ask",
                "/api/orders", "/api/orders/{id}", "/api/orders/{id}/status",
                "/api/riders/{id}/location", "/api/riders/{id}/offers", "/api/riders/{id}/offers/{offerId}/accept");
        assertTrue(paths.get("/api/orders").at("/post/security/0").has("bearerAuth"));
        assertTrue(paths.get("/api/payments/webhook").get("post").path("security").isEmpty());
        assertTrue(paths.get("/api/support/ask").at("/post/security/0").has("bearerAuth"));
        assertTrue(paths.get("/api/orders/{id}/track").at("/get/security/0").has("bearerAuth"));
        var operation = paths.get("/api/eval/actors").get("post");
        assertTrue(operation.path("security").isEmpty());
        var request = operation.at("/requestBody/content/application~1json");
        var response = operation.at("/responses/200/content/application~1json");
        var schemas = spec.at("/components/schemas");
        fields(schemas.at("/EvaluationActorsRequest/properties"), "riders","restaurants","customers","near","rider_capacity");
        fields(schemas.at("/Near/properties"), "lat","lng");
        fields(schemas.at("/EvaluationActorsResponse/properties"), "riders","restaurants","customers");
        fields(schemas.at("/RiderActor/properties"), "id","token","capacity");
        fields(schemas.at("/Actor/properties"), "id","token");
        fields(schemas.at("/Login/properties"), "email","password");
        fields(schemas.at("/ErrorBody/properties"), "status","message");
        assertEquals("#/components/schemas/EvaluationActorsRequest", request.at("/schema/$ref").asString());
        assertEquals("#/components/schemas/EvaluationActorsResponse", response.at("/schema/$ref").asString());
        assertEquals(2, request.at("/example/rider_capacity").asInt());
        fields(response.at("/example/riders/0"), "id","token","capacity");
        assertTrue(paths.get("/api/auth/login").at("/post/responses").has("401"));
        assertTrue(operation.get("responses").has("400"));
    }

    private void fields(JsonNode node, String... names) {
        assertEquals(Set.of(names), Set.copyOf(node.propertyNames()));
    }

    @Test
    void businessRoutesStillRequireAuthentication() throws Exception {
        var request = HttpRequest.newBuilder(uri("/api/orders")).POST(HttpRequest.BodyPublishers.noBody()).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(401, response.statusCode());
        assertEquals(401, mapper.readTree(response.body()).get("status").asInt());
    }
}
