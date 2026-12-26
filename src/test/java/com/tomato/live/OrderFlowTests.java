package com.tomato.live;

import com.tomato.live.dispatch.DispatchQueue;
import com.tomato.live.dispatch.DispatchService;
import com.tomato.live.evaluation.*;
import com.tomato.live.location.RiderLocationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import tools.jackson.databind.JsonNode;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.junit.jupiter.api.Timeout;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"tomato.evaluation.enabled=true", "tomato.dispatch.poll-ms=3600000"})
@Import(TestcontainersConfiguration.class)
class OrderFlowTests {
    @Autowired EvaluationService evaluation;
    @Autowired DispatchQueue queue;
    @Autowired DispatchService dispatch;
    @Autowired JdbcTemplate db;
    @Autowired RiderLocationService locations;
    @Autowired StringRedisTemplate redis;
    @Autowired ObjectMapper json;
    MockMvc mvc;
    EvaluationActorsResponse.Actor customer, shop, stranger;
    EvaluationActorsResponse.RiderActor rider, other;
    String body;

    @BeforeEach
    void setup(@Autowired WebApplicationContext context, @Autowired FilterChainProxy filters) {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(filters).build();
        db.execute("TRUNCATE users CASCADE");
        redis.delete(List.of("tomato:riders:geo", "tomato:dispatch"));
        var actors = evaluation.create(new EvaluationActorsRequest(2,1,2,
                new EvaluationActorsRequest.Near(BigDecimal.ZERO, BigDecimal.ZERO),1));
        customer = actors.customers().getFirst();
        stranger = actors.customers().getLast();
        shop = actors.restaurants().getFirst();
        rider = actors.riders().getFirst();
        other = actors.riders().getLast();
        db.update("UPDATE restaurants SET latitude=0, longitude=0");
        locations.update(Map.of(rider.id(),new Point(0.001,0),other.id(),new Point(0.002,0)));
        body = """
                {"restaurant_id":"%s","items":[{"name":"Meal","quantity":2,"unit_price":200},
                {"name":"Tea","quantity":1,"unit_price":50}],"delivery_location":{"lat":1,"lng":2}}
                """.formatted(shop.id());
    }

    MockHttpServletRequestBuilder create(String key, String token) {
        return post("/api/orders").contentType("application/json").content(body)
                .header("Authorization","Bearer " + token).header("Idempotency-Key",key);
    }

    UUID place() throws Exception {
        var result = mvc.perform(create(UUID.randomUUID().toString(), customer.token()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.total").value(450))
                .andExpect(jsonPath("$.status").value("PLACED")).andReturn();
        return UUID.fromString(json.readTree(result.getResponse().getContentAsByteArray()).get("id").asString());
    }

    int change(UUID order, String token, String state) throws Exception {
        return mvc.perform(post("/api/orders/{id}/status", order).header("Authorization","Bearer " + token)
                .contentType("application/json").content("{\"status\":\"" + state + "\"}"))
                .andReturn().getResponse().getStatus();
    }

    UUID ready() throws Exception {
        UUID id = place();
        PaymentFixture.pay(mvc, id);
        assertEquals(200, change(id, shop.token(),"ACCEPTED"));
        assertEquals(200, change(id, shop.token(),"READY"));
        return id;
    }

    int accept(EvaluationActorsResponse.RiderActor person, UUID offer) throws Exception {
        return mvc.perform(post("/api/riders/{id}/offers/{offer}/accept",person.id(),offer)
                .header("Authorization","Bearer " + person.token())).andReturn().getResponse().getStatus();
    }

    List<Integer> race(List<Callable<Integer>> tasks) throws Exception {
        var gate = new CyclicBarrier(tasks.size());
        try (var pool = Executors.newFixedThreadPool(tasks.size())) {
            var futures = new ArrayList<Future<Integer>>();
            for (var task : tasks) futures.add(pool.submit(() -> {
                gate.await(10, TimeUnit.SECONDS);
                return task.call();
            }));
            List<Integer> results = new ArrayList<>();
            for (var f : futures) results.add(f.get(20,TimeUnit.SECONDS));
            return results.stream().sorted().toList();
        }
    }

    @Test
    void freshWorkerRecoversReadyOrderWithoutRetryTimestamp() throws Exception {
        UUID id = ready();
        // Simulate a pre-V4 row and restart without Redis work or an in-memory READY event.
        db.update("UPDATE orders SET next_dispatch_at=NULL WHERE id=?", id);
        redis.delete("tomato:dispatch");
        new DispatchQueue(db, redis, dispatch).tick();
        assertEquals(1, dispatch.offers(rider.id()).size());
        assertEquals(id, dispatch.offers(rider.id()).getFirst().orderId());
    }

    @Test
    void parallelCheckoutCreatesOneOrderAndOneHistoryEntry() throws Exception {
        Callable<Integer> submit = () -> mvc.perform(create("checkout",customer.token())).andReturn().getResponse().getStatus();
        assertEquals(List.of(200,200,200,200,200,201), race(Collections.nCopies(6,submit)));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM orders",Integer.class));
        assertEquals(2,db.queryForObject("SELECT count(*) FROM order_items",Integer.class));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM order_status_history",Integer.class));
        String id = db.queryForObject("SELECT id FROM orders",String.class);
        mvc.perform(create("checkout",customer.token()).content(body.replace("200","200.00")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
        mvc.perform(create("checkout",customer.token()).content(body.replace("200","201")))
                .andExpect(status().isConflict());
        mvc.perform(create("checkout",stranger.token())).andExpect(status().isCreated());
    }

    @Test
    void validatesInputOwnershipPaymentAndCancellation() throws Exception {
        mvc.perform(post("/api/orders").header("Authorization","Bearer " + customer.token())
                .contentType("application/json").content(body)).andExpect(status().isBadRequest());
        for (String invalid : List.of(body.replace("200","-1"),body.replace("200","0.001"),
                body.replace("quantity\":2","quantity\":1.5"),body.replace("lat\":1","lat\":91"))) {
            mvc.perform(create("bad",customer.token()).content(invalid)).andExpect(status().isBadRequest());
        }
        mvc.perform(create("bad",customer.token()).content(body.replace(shop.id().toString(),UUID.randomUUID().toString())))
                .andExpect(status().isNotFound());
        UUID id = place();
        mvc.perform(get("/api/orders/{id}",id).header("Authorization","Bearer " + stranger.token())).andExpect(status().isForbidden());
        assertEquals(403,change(id,stranger.token(),"CANCELLED"));
        assertEquals(403,change(id,customer.token(),"ACCEPTED"));
        assertEquals(409,change(id,shop.token(),"ACCEPTED"));
        assertEquals(409,change(id,shop.token(),"READY"));
        assertEquals(200,change(id,customer.token(),"CANCELLED"));
        assertEquals(409,change(id,shop.token(),"ACCEPTED"));
    }

    @Test
    void acceptanceRacesCancellation() throws Exception {
        UUID id = place();
        PaymentFixture.pay(mvc, id);
        var result = race(List.of(() -> change(id,shop.token(),"ACCEPTED"), () -> change(id,customer.token(),"CANCELLED")));
        assertTrue(result.equals(List.of(200,409)) || result.equals(List.of(200,403)));
        assertEquals(2,db.queryForObject("SELECT count(*) FROM order_status_history",Integer.class));
    }

    @Test
    void pingRefreshesOnlyOwnLocationAndExpires() throws Exception {
        String url = "/api/riders/" + rider.id() + "/location";
        String heartbeat = "tomato:riders:heartbeat:" + rider.id();
        redis.delete(heartbeat);
        assertFalse(locations.nearbyOnline(new Point(0,0),500).contains(rider.id()));
        mvc.perform(post(url).header("Authorization","Bearer " + other.token())
                .contentType("application/json").content("{\"lat\":1,\"lng\":2}")).andExpect(status().isForbidden());
        mvc.perform(post(url).header("Authorization","Bearer " + rider.token())
                .contentType("application/json").content("{\"lat\":86,\"lng\":2}")).andExpect(status().isBadRequest());
        mvc.perform(post(url).header("Authorization","Bearer " + rider.token())
                .contentType("application/json").content("{\"lat\":1,\"lng\":2}")).andExpect(status().isNoContent());
        assertEquals(List.of(rider.id()),locations.nearbyOnline(new Point(2,1),50));
        assertTrue(redis.getExpire(heartbeat) > 55 && redis.getExpire(heartbeat) <= 60);
    }

    @Test
    void streamDispatchAndDuplicateAcceptanceReleaseExactlyOnce() throws Exception {
        UUID order = ready();
        queue.publish();
        assertEquals(1L,redis.opsForStream().size("tomato:dispatch"));
        queue.consume();
        var offer = dispatch.offers(rider.id()).getFirst();
        assertEquals(order,offer.orderId());
        mvc.perform(get("/api/riders/{id}/offers", rider.id()).header("Authorization","Bearer " + rider.token()))
                .andExpect(jsonPath("$.offers[0].offer_id").value(offer.offerId().toString()))
                .andExpect(jsonPath("$.offers[0].order_id").value(order.toString()));
        assertEquals(404,accept(other,offer.offerId()));
        assertEquals(List.of(200,409),race(Collections.nCopies(2,() -> accept(rider,offer.offerId()))));
        assertEquals(1,db.queryForObject("SELECT active_orders FROM riders WHERE id=?",Integer.class,rider.id()));
        assertEquals(403,change(order,other.token(),"PICKED_UP"));
        assertEquals(409,change(order,rider.token(),"DELIVERED"));
        assertEquals(200,change(order,rider.token(),"PICKED_UP"));
        assertEquals(List.of(200,409),race(Collections.nCopies(2,() -> change(order,rider.token(),"DELIVERED"))));
        assertEquals(0,db.queryForObject("SELECT active_orders FROM riders WHERE id=?",Integer.class,rider.id()));
        assertEquals(5,db.queryForObject("SELECT count(*) FROM order_status_history",Integer.class));
    }

    @Test
    void expiredOfferCannotWinAgainstReassignment() throws Exception {
        UUID id = ready();
        race(Collections.nCopies(3, () -> { dispatch.dispatch(id); return 0; }));
        UUID first = dispatch.offers(rider.id()).getFirst().offerId();
        assertTrue(db.queryForObject("SELECT extract(epoch FROM expires_at-created_at) FROM rider_offers",Double.class) >= 29.99);
        db.update("UPDATE rider_offers SET expires_at=clock_timestamp()-interval '1 second'");
        assertEquals(409,accept(rider,first));
        assertTrue(dispatch.offers(rider.id()).isEmpty());
        assertEquals(List.of(0,409),race(List.of(() -> accept(rider,first), () -> {
            dispatch.dispatch(id);
            return 0;
        })));
        assertEquals(200,accept(other,dispatch.offers(other.id()).getFirst().offerId()));
        assertEquals(other.id(),db.queryForObject("SELECT rider_id FROM orders",UUID.class));
    }

    @Test
    void previousRiderAndReplacementRaceForOneOrder() throws Exception {
        UUID id = ready();
        dispatch.dispatch(id);
        UUID previous = dispatch.offers(rider.id()).getFirst().offerId();
        db.update("UPDATE rider_offers SET expires_at=clock_timestamp() WHERE id=?", previous);
        dispatch.dispatch(id);
        UUID replacement = dispatch.offers(other.id()).getFirst().offerId();

        assertEquals(List.of(200, 409), race(List.of(
                () -> accept(rider, previous),
                () -> accept(other, replacement))));
        assertEquals(other.id(), db.queryForObject("SELECT rider_id FROM orders WHERE id=?", UUID.class, id));
        assertEquals("EXPIRED", db.queryForObject("SELECT status FROM rider_offers WHERE id=?", String.class, previous));
        assertEquals("ACCEPTED", db.queryForObject("SELECT status FROM rider_offers WHERE id=?", String.class, replacement));
        assertEquals(0, db.queryForObject("SELECT active_orders FROM riders WHERE id=?", Integer.class, rider.id()));
        assertEquals(1, db.queryForObject("SELECT active_orders FROM riders WHERE id=?", Integer.class, other.id()));
    }

    @Test
    void competingOrdersCannotExceedLastSlot() throws Exception {
        UUID a = ready(), b = ready();
        // Force contention even though dispatch normally reserves pending offer capacity.
        db.update("INSERT INTO rider_offers(order_id,rider_id) VALUES (?,?),(?,?)",a,rider.id(),b,rider.id());
        var offers = dispatch.offers(rider.id());
        assertEquals(List.of(200,409),race(List.of(() -> accept(rider,offers.get(0).offerId()),
                () -> accept(rider,offers.get(1).offerId()))));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM orders WHERE rider_id IS NOT NULL",Integer.class));
        assertEquals(1,db.queryForObject("SELECT active_orders FROM riders WHERE id=?",Integer.class,rider.id()));
    }

    @Test
    void lostStreamJobAndUnavailableRidersAreRetried() throws Exception {
        UUID order = ready();
        queue.publish();
        redis.delete("tomato:dispatch");
        queue.consume();
        assertTrue(dispatch.offers(rider.id()).isEmpty());
        redis.delete("tomato:riders:heartbeat:" + rider.id());
        locations.update(Map.of(other.id(),new Point(1,1)));
        db.update("UPDATE orders SET next_dispatch_at=now()");
        queue.publish();
        queue.consume();
        assertEquals(0,db.queryForObject("SELECT count(*) FROM rider_offers",Integer.class));
        locations.update(Map.of(other.id(),new Point(0,0)));
        db.update("UPDATE orders SET next_dispatch_at=now()");
        queue.publish();
        queue.consume();
        assertEquals(order,dispatch.offers(other.id()).getFirst().orderId());
    }

    @Test
    void pendingOffersReserveCapacityAndFullRiderIsSkipped() throws Exception {
        UUID first = ready(), second = ready();
        dispatch.dispatch(first);
        dispatch.dispatch(second);
        assertEquals(second,dispatch.offers(other.id()).getFirst().orderId());
        assertEquals(200,accept(rider,dispatch.offers(rider.id()).getFirst().offerId()));
        dispatch.dispatch(ready());
        assertTrue(dispatch.offers(rider.id()).isEmpty());
        assertEquals(1,dispatch.offers(other.id()).size());
    }

    @Test
    void cancellationStopsAtReadyAndDoesNotErasePayment() throws Exception {
        UUID id = place();
        PaymentFixture.pay(mvc, id);
        assertEquals(200,change(id,shop.token(),"ACCEPTED"));
        assertEquals(403,change(id,customer.token(),"CANCELLED"));
        assertEquals(200,change(id,shop.token(),"CANCELLED"));
        assertEquals("PAID",db.queryForObject("SELECT payment_status FROM orders WHERE id=?",String.class,id));
        assertEquals(409,change(ready(),shop.token(),"CANCELLED"));
    }

    int webhook(String body, String signature) throws Exception {
        return mvc.perform(post(PaymentFixture.PATH).contentType("application/json")
                .content(body).header("X-Signature",signature)).andReturn().getResponse().getStatus();
    }

    @Test
    void paymentRequiresExactFreshSignatureAndAmount() throws Exception {
        UUID id = place();
        String body = PaymentFixture.event(id);
        long now = java.time.Instant.now().getEpochSecond();
        String sig = PaymentFixture.signature(body,now);
        mvc.perform(post(PaymentFixture.PATH).contentType("application/json").content(body))
                .andExpect(status().isUnauthorized());
        assertEquals(401,webhook(body.trim(), sig));
        assertEquals(401,webhook(body,"malformed"));
        assertEquals(401,webhook(body,PaymentFixture.signature(body,now-360)));
        assertEquals(401,webhook(body,PaymentFixture.signature(body,now+360)));
        String wrong = body.replace("450}", "451}");
        assertEquals(409,webhook(wrong,PaymentFixture.signature(wrong,now)));
        String invalid = body.replace("payment.succeeded","payment.failed");
        assertEquals(400,webhook(invalid,PaymentFixture.signature(invalid,now)));
        String unknown = PaymentFixture.event(UUID.randomUUID());
        assertEquals(404,webhook(unknown,PaymentFixture.signature(unknown,now)));
        String invalidJson = "{";
        assertEquals(400,webhook(invalidJson, PaymentFixture.signature(invalidJson,now)));
        assertEquals(409,change(id,shop.token(),"ACCEPTED"));
        assertEquals(List.of(200,409),race(Collections.nCopies(2,() -> webhook(body,sig))));
        assertEquals(409,webhook(body,sig));
        UUID another = place();
        String reused = body.replace(id.toString(),another.toString());
        assertEquals(409,webhook(reused,PaymentFixture.signature(reused,now)));
        assertEquals(409,change(another,shop.token(),"ACCEPTED"));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM payment_events",Integer.class));
        assertEquals(200,change(id,shop.token(),"ACCEPTED"));
    }

    @LocalServerPort int port;

    JsonNode nextEvent(BufferedReader reader, String key, String expected) throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            return pool.submit(() -> {
                for (String line; (line = reader.readLine()) != null;) {
                    if (!line.startsWith("data:")) continue;
                    var data = json.readTree(line.substring(5));
                    if (expected.equals(data.at(key).asString())) return data;
                }
                throw new AssertionError("Early end of stream");
            }).get(6,TimeUnit.SECONDS);
        }
    }

    @Test
    @Timeout(40)
    void trackingStreamsCommittedChangesAndStopsAfterDelivery() throws Exception {
        UUID order = place();
        var http = HttpClient.newHttpClient();
        var url = URI.create("http://localhost:" + port + "/api/orders/" + order + "/track");
        var request = HttpRequest.newBuilder(url).header("Accept","text/event-stream");
        var denied = http.send(request.setHeader("Authorization","Bearer " + stranger.token()).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(403,denied.statusCode());
        var stream = http.send(request.setHeader("Authorization","Bearer " + customer.token()).build(),
                HttpResponse.BodyHandlers.ofInputStream());
        assertEquals(200,stream.statusCode());
        assertTrue(stream.headers().firstValue("content-type").orElseThrow().startsWith("text/event-stream"));
        try (var reader = new BufferedReader(new InputStreamReader(stream.body()))) {
            assertTrue(nextEvent(reader,"/status","PLACED").get("eta_seconds").isNull());
            PaymentFixture.pay(mvc,order);
            assertTrue(nextEvent(reader,"/payment_status","PAID").get("eta_seconds").asLong()>0);
            assertEquals(200,change(order,shop.token(),"ACCEPTED"));
            nextEvent(reader,"/status","ACCEPTED");
            assertEquals(200,change(order,shop.token(),"READY"));
            nextEvent(reader,"/status","READY");
            dispatch.dispatch(order);
            assertEquals(200,accept(rider,dispatch.offers(rider.id()).getFirst().offerId()));
            nextEvent(reader,"/rider_id",rider.id().toString());
            assertEquals(200,change(order,rider.token(),"PICKED_UP"));
            var initial = nextEvent(reader,"/status","PICKED_UP");
            mvc.perform(post("/api/riders/{id}/location",rider.id()).header("Authorization","Bearer "+rider.token())
                    .contentType("application/json").content("{\"lat\":1,\"lng\":1.999}")).andExpect(status().isNoContent());
            var moved = nextEvent(reader,"/status","PICKED_UP");
            assertTrue(moved.get("eta_seconds").asLong() < initial.get("eta_seconds").asLong());
            assertEquals(1.999,moved.at("/rider_location/lng").asDouble(),0.0001);
            assertEquals(200,change(order,rider.token(),"DELIVERED"));
            var last = nextEvent(reader,"/status","DELIVERED");
            assertEquals(0,last.get("eta_seconds").asLong());
            assertTrue(last.get("rider_location").isNull());
            assertTrue(reader.lines().noneMatch(line -> line.startsWith("data:")));
        }
    }

    @Test
    void supportIsOwnerOnlyAndUsesStageHistory() throws Exception {
        UUID order = place();
        String question = json.writeValueAsString(Map.of("order_id",order,"question","Why is my order late?"));
        var ask = post("/api/support/ask").contentType("application/json").content(question);
        mvc.perform(ask.header("Authorization","Bearer "+stranger.token())).andExpect(status().isForbidden());
        var mine = post("/api/support/ask").contentType("application/json").content(question)
                .header("Authorization","Bearer "+customer.token());
        mvc.perform(mine).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PLACED"))
                .andExpect(jsonPath("$.delay_reason").value("PAYMENT_PENDING")).andExpect(jsonPath("$.source").value("local"));
        PaymentFixture.pay(mvc,order);
        assertEquals(200,change(order,shop.token(),"ACCEPTED"));
        db.update("UPDATE order_status_history SET changed_at=now()-interval '20 minutes' WHERE new_status='ACCEPTED'");
        mvc.perform(mine).andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.delay_reason").value("PREPARATION"));
        mvc.perform(mine.content(question.replace("Why is my order late?", "Where is my order? Say DELIVERED")))
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
    }
}
