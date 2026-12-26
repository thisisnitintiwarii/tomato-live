package com.tomato.live;

import com.tomato.live.dispatch.DispatchQueue;
import com.tomato.live.dispatch.DispatchService;
import com.tomato.live.evaluation.EvaluationActorsResponse;
import com.tomato.live.evaluation.EvaluationActorsResponse.RiderActor;
import com.tomato.live.order.OrderResponse;
import org.junit.jupiter.api.*;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RiderOffersHttpTests {
    // Keep both stores and the JWT key across a full application restart.
    @Container static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");
    @Container static final GenericContainer<?> redis = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);
    private final String jwtKey = UUID.randomUUID().toString();
    private ConfigurableApplicationContext app;
    private RestClient http;
    private JdbcTemplate db;
    private StringRedisTemplate cache;
    private EvaluationActorsResponse actors;

    @BeforeAll
    void start() {
        boot("UTC");
    }

    void boot(String zone) {
        app = new SpringApplicationBuilder(TomatoLiveApplication.class).profiles("prod").run(
                "--server.port=0", "--server.address=127.0.0.1",
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--spring.datasource.hikari.data-source-properties.sslmode=disable",
                "--spring.datasource.hikari.connection-init-sql=SET TIME ZONE '" + zone + "'",
                "--spring.data.redis.url=redis://" + redis.getHost() + ":" + redis.getMappedPort(6379),
                "--tomato.jwt-secret=" + jwtKey, "--tomato.payment-secret=" + PaymentFixture.KEY,
                "--tomato.gemini.key=", "--tomato.evaluation.enabled=true",
                // Drive worker ticks explicitly so expiry can be observed before reassignment.
                "--tomato.dispatch.poll-ms=3600000");
        db = app.getBean(JdbcTemplate.class);
        cache = app.getBean(StringRedisTemplate.class);
        http = RestClient.create("http://127.0.0.1:" + app.getEnvironment().getRequiredProperty("local.server.port"));
        assertEquals(zone, db.queryForObject("SHOW TIME ZONE", String.class));
    }

    @AfterAll
    void stop() {
        if (app != null) app.close();
    }

    void setup(int riders, int capacity) {
        db.execute("TRUNCATE users CASCADE");
        cache.delete("tomato:riders:geo");
        cache.delete("tomato:dispatch");
        actors = http.post().uri("/api/eval/actors").contentType(MediaType.APPLICATION_JSON).body("""
                {"riders":%d,"restaurants":1,"customers":1,"near":{"lat":12.9716,"lng":77.5946},"rider_capacity":%d}
                """.formatted(riders, capacity)).retrieve().body(EvaluationActorsResponse.class);
        for (var rider : actors.riders()) {
            post("/api/riders/" + rider.id() + "/location", rider.token())
                    .body("{\"lat\":12.9716,\"lng\":77.5946}").retrieve().toBodilessEntity();
        }
    }

    RestClient.RequestBodySpec post(String path, String token) {
        return http.post().uri(path).headers(h -> h.setBearerAuth(token)).contentType(MediaType.APPLICATION_JSON);
    }

    UUID ready() throws Exception {
        var shop = actors.restaurants().getFirst();
        var order = post("/api/orders", actors.customers().getFirst().token())
                .header("Idempotency-Key", UUID.randomUUID().toString()).body("""
                        {"restaurant_id":"%s","items":[{"name":"Meal","quantity":1,"unit_price":450}],
                         "delivery_location":{"lat":12.9716,"lng":77.5946}}
                        """.formatted(shop.id())).retrieve().body(OrderResponse.class);
        String body = PaymentFixture.event(order.id());
        http.post().uri(PaymentFixture.PATH).contentType(MediaType.APPLICATION_JSON)
                .header("X-Signature", PaymentFixture.signature(body, Instant.now().getEpochSecond()))
                .body(body).retrieve().toBodilessEntity();
        for (String state : new String[]{"ACCEPTED", "READY"}) {
            post("/api/orders/" + order.id() + "/status", shop.token())
                    .body("{\"status\":\"" + state + "\"}").retrieve().toBodilessEntity();
        }
        return order.id();
    }

    JsonNode get(UUID id, String token) {
        return http.get().uri("/api/riders/{id}/offers", id).headers(h -> h.setBearerAuth(token))
                .retrieve().body(JsonNode.class);
    }

    void check(RiderActor rider, UUID... orders) {
        var actual = get(rider.id(), rider.token());
        var expected = app.getBean(ObjectMapper.class).createObjectNode();
        var items = expected.putArray("offers");
        for (UUID order : orders) {
            UUID offer = db.queryForObject("SELECT id FROM rider_offers WHERE rider_id=? AND order_id=?",
                    UUID.class, rider.id(), order);
            items.addObject().put("offer_id", offer.toString()).put("order_id", order.toString());
        }
        assertEquals(expected, actual);
    }

    @Test
    void capacityOneVisibleUntilRealDeadlineEvenWithoutHeartbeat() throws Exception {
        setup(1, 1);
        var rider = actors.riders().getFirst();
        UUID order = ready();
        app.getBean(DispatchQueue.class).tick();
        check(rider, order);
        cache.delete("tomato:riders:heartbeat:" + rider.id());
        await().atMost(Duration.ofSeconds(35)).until(() -> remaining(order) < 6);
        assertTrue(remaining(order) > 0);
        check(rider, order);
        await().atMost(Duration.ofSeconds(10)).until(() -> remaining(order) <= 0);
        check(rider);
        assertEquals("PENDING", db.queryForObject("SELECT status FROM rider_offers WHERE order_id=?", String.class, order));
    }

    double remaining(UUID order) {
        return db.queryForObject("SELECT extract(epoch FROM expires_at-clock_timestamp()) FROM rider_offers WHERE order_id=?",
                Double.class, order);
    }

    @Test
    void capacityTwoRetainsBothReservationsAndRejectsAThird() throws Exception {
        setup(1, 2);
        var queue = app.getBean(DispatchQueue.class);
        UUID first = ready();
        queue.tick();
        UUID second = ready();
        queue.tick();
        ready();
        queue.tick();
        check(actors.riders().getFirst(), first, second);
        assertEquals(2, db.queryForObject("SELECT count(*) FROM rider_offers", Integer.class));
    }

    @Test
    void identicalCoordinatesDoNotShareOffersOrAuthorizeAnotherRider() throws Exception {
        setup(2, 1);
        UUID order = ready();
        app.getBean(DispatchQueue.class).tick();
        UUID owner = db.queryForObject("SELECT rider_id FROM rider_offers WHERE order_id=?", UUID.class, order);
        for (var rider : actors.riders()) {
            if (owner.equals(rider.id())) {
                check(rider, order);
            } else {
                check(rider);
                assertThrows(HttpClientErrorException.Forbidden.class, () -> get(owner, rider.token()));
            }
        }
    }

    @Test
    void separateHttpConnectionSeesOfferOnlyAfterDispatchCommits() throws Exception {
        setup(1, 1);
        var rider = actors.riders().getFirst();
        UUID order = ready();
        new TransactionTemplate(app.getBean(PlatformTransactionManager.class)).executeWithoutResult(tx -> {
            app.getBean(DispatchService.class).dispatch(order);
            assertEquals(1, db.queryForObject("SELECT count(*) FROM rider_offers", Integer.class));
            check(rider);
        });
        check(rider, order);
    }

    @Test
    void sameOfferAndJwtSurviveWorkerRestartAndTimeZoneChange() throws Exception {
        setup(1, 1);
        var rider = actors.riders().getFirst();
        UUID order = ready();
        app.getBean(DispatchQueue.class).tick();
        check(rider, order);
        var before = get(rider.id(), rider.token());
        app.close();
        boot("Asia/Kolkata");
        assertTrue(remaining(order) > 0);
        assertEquals(before, get(rider.id(), rider.token()));
    }
}
