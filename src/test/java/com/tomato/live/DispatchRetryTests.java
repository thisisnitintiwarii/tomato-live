package com.tomato.live;

import com.tomato.live.evaluation.EvaluationActorsRequest;
import com.tomato.live.evaluation.EvaluationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles("prod")
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {
        "tomato.evaluation.enabled=true", "PORT=0",
        // Testcontainers supplies connection details. Its disposable PostgreSQL runs without TLS.
        "spring.datasource.hikari.data-source-properties.sslmode=disable"
})
class DispatchRetryTests {
    @Autowired EvaluationService evaluation;
    @Autowired JdbcTemplate db;
    @Autowired StringRedisTemplate redis;
    @Autowired ObjectMapper json;

    @Test
    void scheduledWorkerRetriesWhenOfflineRiderPings(@Autowired WebApplicationContext context,
                                                     @Autowired FilterChainProxy filters) throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(filters).build();
        var near = new EvaluationActorsRequest.Near(new BigDecimal("12.9716"), new BigDecimal("77.5946"));
        var actors = evaluation.create(new EvaluationActorsRequest(1, 1, 1, near, 2));
        var rider = actors.riders().getFirst();
        var shop = actors.restaurants().getFirst();
        db.update("UPDATE restaurants SET latitude=12.969345, longitude=77.595292 WHERE id=?", shop.id());
        // Simulate silence for 60 seconds. The stale GEO member remains.
        assertTrue(redis.delete("tomato:riders:heartbeat:" + rider.id()));
        var result = mvc.perform(post("/api/orders").contentType("application/json")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .header("Authorization", "Bearer " + actors.customers().getFirst().token())
                .content("""
                        {"restaurant_id":"%s","items":[{"name":"Meal","quantity":1,"unit_price":450}],
                         "delivery_location":{"lat":12.9716,"lng":77.5946}}
                        """.formatted(shop.id()))).andExpect(status().isCreated()).andReturn();
        UUID id = UUID.fromString(json.readTree(result.getResponse().getContentAsByteArray()).get("id").asString());
        PaymentFixture.pay(mvc, id);
        for (String target : new String[]{"ACCEPTED", "READY"}) {
            mvc.perform(post("/api/orders/{id}/status", id).contentType("application/json")
                    .header("Authorization", "Bearer " + shop.token())
                    .content("{\"status\":\"" + target + "\"}")).andExpect(status().isOk());
        }

        // XDEL leaves an empty stream. Seeing it proves the scheduled consumer finished an attempt.
        await().atMost(Duration.ofSeconds(15)).until(() -> redis.hasKey("tomato:dispatch")
                && redis.opsForStream().size("tomato:dispatch") == 0);
        assertEquals(0, db.queryForObject("SELECT count(*) FROM rider_offers WHERE order_id=?", Integer.class, id));
        assertTrue(db.queryForObject("""
                SELECT status='READY' AND payment_status='PAID' AND rider_id IS NULL
                    AND next_dispatch_at > to_timestamp(0) FROM orders WHERE id=?
                """, Boolean.class, id));

        mvc.perform(post("/api/riders/{id}/location", rider.id()).contentType("application/json")
                .header("Authorization", "Bearer " + rider.token())
                .content("{\"lat\":12.9716,\"lng\":77.5946}")).andExpect(status().isNoContent());
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                mvc.perform(get("/api/riders/{id}/offers", rider.id())
                        .header("Authorization", "Bearer " + rider.token()))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.offers.length()").value(1))
                        .andExpect(jsonPath("$.offers[0].order_id").value(id.toString()))
                        .andExpect(jsonPath("$.offers[0].offer_id").isNotEmpty()));
    }
}
