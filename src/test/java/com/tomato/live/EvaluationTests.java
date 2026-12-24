package com.tomato.live;

import com.tomato.live.auth.TokenService;
import com.tomato.live.location.RiderLocationService;
import com.tomato.live.restaurant.RestaurantRepository;
import com.tomato.live.rider.RiderRepository;
import com.tomato.live.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"tomato.evaluation.enabled=true", "tomato.evaluation.max-restaurants=20"})
@Import(TestcontainersConfiguration.class)
class EvaluationTests {
    private static final String GEO = "tomato:riders:geo";
    private static final String PATH = "/api/eval/actors";
    @Autowired UserRepository users;
    @Autowired RiderRepository riders;
    @Autowired RestaurantRepository restaurants;
    @Autowired StringRedisTemplate redis;
    @Autowired RiderLocationService locations;
    @Autowired TokenService tokens;
    @Autowired ObjectMapper mapper;
    MockMvc mvc;

    @BeforeEach
    void setup(@Autowired WebApplicationContext context, @Autowired FilterChainProxy filters) {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(filters).build();
    }

    String request(int riders, int restaurants, int customers) {
        return """
                {"riders":%d,"restaurants":%d,"customers":%d,
                 "near":{"lat":12.9716,"lng":77.5946},"rider_capacity":3}
                """.formatted(riders, restaurants, customers);
    }

    JsonNode create(String body) throws Exception {
        var result = mvc.perform(post(PATH).contentType("application/json").content(body))
                .andExpect(status().isOk()).andReturn();
        return mapper.readTree(result.getResponse().getContentAsByteArray());
    }

    UUID verify(JsonNode actor, String role) {
        assertEquals(role.equals("RIDER") ? Set.of("id","token","capacity") : Set.of("id","token"),
                Set.copyOf(actor.propertyNames()));
        var jwt = tokens.decode(actor.get("token").asString());
        assertEquals(role, jwt.getClaimAsString("role"));
        assertEquals(actor.get("id").asString(), jwt.getSubject());
        return UUID.fromString(jwt.getSubject());
    }

    @Test
    void exactContractAndAuthentication() throws Exception {
        var body = create(request(1, 1, 1));
        assertEquals(Set.of("riders","restaurants","customers"), Set.copyOf(body.propertyNames()));
        for (String field : body.propertyNames()) {
            assertTrue(body.get(field).isArray());
            assertEquals(1, body.get(field).size());
        }
        var rider = body.get("riders").get(0);
        var restaurant = body.get("restaurants").get(0);
        var customer = body.get("customers").get(0);
        var id = verify(rider, "RIDER");
        var profile = riders.findById(id).orElseThrow();
        assertEquals(3, rider.get("capacity").asInt());
        assertEquals(3, profile.getCapacity());
        assertEquals(0, profile.getActiveOrders());
        var shop = restaurants.findById(verify(restaurant, "RESTAURANT")).orElseThrow();
        assertNearby(new Point(shop.getLongitude().doubleValue(), shop.getLatitude().doubleValue()));
        verify(customer, "CUSTOMER");
        mvc.perform(get("/api/riders/{id}/offers", id).header("Authorization", "Bearer " + rider.get("token").asString()))
                .andExpect(status().isOk());
        String orderBody = """
                {"restaurant_id":"%s","items":[{"name":"Tea","quantity":1,"unit_price":20}],
                 "delivery_location":{"lat":12.97,"lng":77.59}}
                """.formatted(restaurant.get("id").asString());
        var created = mvc.perform(post("/api/orders").header("Authorization", "Bearer " + customer.get("token").asString())
                .header("Idempotency-Key", "demo").contentType("application/json").content(orderBody))
                .andExpect(status().isCreated()).andReturn();
        var orderId = mapper.readTree(created.getResponse().getContentAsByteArray()).get("id").asString();
        mvc.perform(get("/api/orders/{id}", orderId).header("Authorization", "Bearer " + restaurant.get("token").asString()))
                .andExpect(status().isOk());
        mvc.perform(post("/api/orders")).andExpect(status().isUnauthorized());

        assertNearby(redis.opsForGeo().position(GEO, id.toString()).getFirst());
        String heartbeat = "tomato:riders:heartbeat:" + id;
        long ttl = redis.getExpire(heartbeat);
        assertTrue(ttl > 0 && ttl <= 60);
        Point center = new Point(77.5946, 12.9716);
        assertTrue(locations.nearbyOnline(center, 500).contains(id));
        redis.delete(heartbeat);
        assertFalse(locations.nearbyOnline(center, 500).contains(id));
    }

    void assertNearby(Point point) {
        double north = Math.toRadians(point.getY() - 12.9716);
        double east = Math.toRadians(point.getX() - 77.5946) * Math.cos(Math.toRadians(12.9716));
        assertTrue(Math.hypot(north, east) * 6_371_000 <= 500);
    }

    @Test
    void rejectsInvalidRequestsBeforeWriting() throws Exception {
        long before = users.count();
        String valid = request(1, 1, 1);
        for (String invalid : new String[]{request(-1,1,1), request(1,-1,1), request(1,1,-1),
                request(1,21,1), valid.replace("12.9716","86"), valid.replace("12.9716","-91"),
                valid.replace("77.5946","181"), valid.replace("12.9716","\"12.9716\""), valid.replace("capacity\":3","capacity\":0"),
                valid.replace("rider_capacity","riderCapacity"), valid.replace("riders\":1","riders\":1.2"),
                valid.replace("customers\":1","customers\":\"1\""), "{}"}) {
            mvc.perform(post(PATH).contentType("application/json").content(invalid))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
        }
        assertEquals(before, users.count());
    }

    @Test
    void zerosAndCoordinateBoundaries() throws Exception {
        var empty = create(request(0,0,0));
        assertEquals("{\"riders\":[],\"restaurants\":[],\"customers\":[]}", empty.toString());
        var shops = create(request(0,1,0).replace("12.9716","90").replace("77.5946","180"));
        assertEquals(1, shops.get("restaurants").size());
        var ridersOnly = create(request(10,0,0).replace("12.9716","85.05112878").replace("77.5946","-180"));
        assertEquals(10, ridersOnly.get("riders").size());
    }

    @Test
    void concurrentAndRepeatedRequests() throws Exception {
        long before = users.count();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> create(request(2,1,2)));
            var second = pool.submit(() -> create(request(2,1,2)));
            assertNotEquals(first.get().get("riders").get(0).get("id"), second.get().get("riders").get(0).get("id"));
        }
        create(request(0,0,1));
        assertEquals(before + 11, users.count());
    }

    @Test
    void largeBatch() throws Exception {
        long before = users.count();
        long start = System.nanoTime();
        var body = create(request(100,10,300).replace("capacity\":3","capacity\":2"));
        System.out.println("410 actors via MockMvc in " + (System.nanoTime() - start) / 1_000_000 + " ms");
        assertEquals(100, body.get("riders").size());
        assertEquals(10, body.get("restaurants").size());
        assertEquals(300, body.get("customers").size());
        assertEquals(before + 410, users.count());
        var online = locations.nearbyOnline(new Point(77.5946,12.9716),500);
        for (var rider : body.get("riders")) {
            assertEquals(2, rider.get("capacity").asInt());
            assertTrue(online.contains(UUID.fromString(rider.get("id").asString())));
        }
    }

    @Test
    void redisFailureRollsBackDatabase() throws Exception {
        long before = users.count();
        String backup = GEO + ":backup";
        boolean hadIndex = redis.hasKey(GEO);
        if (hadIndex) redis.rename(GEO, backup);
        var heartbeats = redis.keys("tomato:riders:heartbeat:*");
        redis.opsForValue().set(GEO, "wrong-type");
        try {
            mvc.perform(post(PATH).contentType("application/json").content(request(1,1,1)))
                    .andExpect(status().isServiceUnavailable());
            assertEquals(before, users.count());
            assertEquals(heartbeats, redis.keys("tomato:riders:heartbeat:*"));
        } finally {
            redis.delete(GEO);
            if (hadIndex) redis.rename(backup, GEO);
        }
    }
}
