package com.tomato.live;

import com.tomato.live.evaluation.EvaluationActorsRequest;
import com.tomato.live.evaluation.EvaluationActorsResponse;
import com.tomato.live.evaluation.EvaluationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// Run explicitly with ./mvnw -Dtest=DispatchLoadIT test. Uses isolated disposable stores.
@SpringBootTest(properties = "tomato.evaluation.enabled=true")
@Import(TestcontainersConfiguration.class)
class DispatchLoadIT {
    @Autowired EvaluationService evaluation;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired WebApplicationContext context;
    @Autowired FilterChainProxy filters;
    MockMvc mvc;

    @Test
    void threeHundredOrdersWithOneHundredMovingRiders() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(filters).build();
        var near = new EvaluationActorsRequest.Near(new BigDecimal("12.9716"), new BigDecimal("77.5946"));
        var actors = evaluation.create(new EvaluationActorsRequest(100,10,300,near,2));
        long start = System.nanoTime();
        long deadline = start + Duration.ofMinutes(2).toNanos();
        int delivered = 0;
        try (var workers = Executors.newFixedThreadPool(8);
             var pings = Executors.newSingleThreadScheduledExecutor()) {
            var updates = pings.scheduleAtFixedRate(() -> {
                for (var rider : actors.riders()) {
                    try {
                        double lat = 12.9716 + ThreadLocalRandom.current().nextDouble(-0.002,0.002);
                        mvc.perform(post("/api/riders/{id}/location",rider.id()).header("Authorization","Bearer " + rider.token())
                                .contentType("application/json").content("{\"lat\":" + lat + ",\"lng\":77.5946}"))
                                .andExpect(status().isNoContent());
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }
            },0,5,TimeUnit.SECONDS);
            try {
                var orders = new ArrayList<Callable<Void>>();
                for (int i = 0; i < 300; i++) {
                    var customer = actors.customers().get(i);
                    var shop = actors.restaurants().get(i % 10);
                    orders.add(() -> {
                        prepare(customer,shop);
                        return null;
                    });
                }
                for (var result : workers.invokeAll(orders)) result.get();
                while (delivered < 300 && System.nanoTime() < deadline) {
                    var jobs = new ArrayList<Callable<Integer>>();
                    for (var rider : actors.riders()) jobs.add(() -> deliver(rider));
                    for (var result : workers.invokeAll(jobs)) delivered += result.get();
                    if (delivered < 300) Thread.sleep(250);
                }
                if (updates.isDone()) updates.get();
            } finally {
                updates.cancel(false);
            }
        }
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        System.out.printf("Delivered %d orders in %d ms with 100 riders%n",delivered,elapsed);
        assertEquals(300, delivered);
        assertTrue(elapsed <= 120000);
        assertEquals(300, db.queryForObject("""
                SELECT count(*) FROM orders o JOIN rider_offers f ON f.order_id=o.id AND f.rider_id=o.rider_id
                WHERE o.status='DELIVERED' AND f.status='ACCEPTED'
                """,Integer.class));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM riders WHERE active_orders<>0",Integer.class));
    }

    void prepare(EvaluationActorsResponse.Actor customer, EvaluationActorsResponse.Actor shop) throws Exception {
        String body = """
                {"restaurant_id":"%s","items":[{"name":"Meal","quantity":1,"unit_price":450}],
                 "delivery_location":{"lat":12.9716,"lng":77.5946}}
                """.formatted(shop.id());
        var result = mvc.perform(post("/api/orders").contentType("application/json").content(body)
                .header("Authorization","Bearer " + customer.token()).header("Idempotency-Key","checkout"))
                .andExpect(status().isCreated()).andReturn();
        String id = json.readTree(result.getResponse().getContentAsByteArray()).get("id").asString();
        PaymentFixture.pay(mvc, id);
        change(id,shop.token(),"ACCEPTED");
        change(id,shop.token(),"READY");
    }

    int deliver(EvaluationActorsResponse.RiderActor rider) throws Exception {
        String path = "/api/riders/" + rider.id() + "/offers";
        var result = mvc.perform(get(path).header("Authorization","Bearer " + rider.token()))
                .andExpect(status().isOk()).andReturn();
        var offers = json.readTree(result.getResponse().getContentAsByteArray()).get("offers");
        for (var offer : offers) {
            String id = offer.get("order_id").asString();
            mvc.perform(post(path + "/" + offer.get("offer_id").asString() + "/accept")
                    .header("Authorization","Bearer " + rider.token())).andExpect(status().isOk());
            change(id,rider.token(),"PICKED_UP");
            change(id,rider.token(),"DELIVERED");
        }
        return offers.size();
    }

    void change(String id, String token, String target) throws Exception {
        mvc.perform(post("/api/orders/{id}/status", id).header("Authorization","Bearer " + token)
                .contentType("application/json").content("{\"status\":\"" + target + "\"}"))
                .andExpect(status().isOk());
    }
}
