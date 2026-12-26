package com.tomato.live;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@ActiveProfiles("prod")
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "tomato.evaluation.enabled=true",
        "spring.datasource.hikari.data-source-properties.sslmode=disable"
})
class SimulatorIT {
    @TempDir Path temp;

    @Test
    void runPublicApiSimulator(@LocalServerPort int port, @Autowired JdbcTemplate db) throws Exception {
        Path output = temp.resolve("simulator.log");
        var command = new ProcessBuilder("python3", "scripts/simulate.py",
                "--base-url", "http://127.0.0.1:" + port)
                .redirectErrorStream(true).redirectOutput(output.toFile());
        command.environment().put("PAYMENT_WEBHOOK_SECRET", PaymentFixture.KEY);
        var simulator = command.start();
        try {
            assertTrue(simulator.waitFor(150, TimeUnit.SECONDS), "Simulator timed out");
            System.out.print(Files.readString(output));
            assertEquals(0, simulator.exitValue());
        } finally {
            if (simulator.isAlive()) simulator.destroyForcibly();
        }
        assertEquals(200, db.queryForObject("SELECT count(*) FROM orders", Integer.class));
        assertEquals(200, db.queryForObject("""
                SELECT count(DISTINCT o.id) FROM orders o
                JOIN rider_offers f ON f.order_id=o.id AND f.rider_id=o.rider_id
                WHERE o.status='DELIVERED' AND o.payment_status='PAID' AND f.status='ACCEPTED'
                """, Integer.class));
        assertEquals(100, db.queryForObject("SELECT count(*) FROM riders WHERE active_orders=0", Integer.class));
    }
}
