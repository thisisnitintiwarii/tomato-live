package com.tomato.live;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {

    @Bean
    DynamicPropertyRegistrar redisTestUrl(GenericContainer<?> redisContainer) {
        return registry -> registry.add("SPRING_DATA_REDIS_URL",
                () -> "redis://" + redisContainer.getHost() + ":" + redisContainer.getMappedPort(6379));
    }

    @Bean
    DynamicPropertyRegistrar jwtTestKey() {
        String key = java.util.UUID.randomUUID().toString() + java.util.UUID.randomUUID();
        return registry -> {
            registry.add("tomato.jwt-secret", () -> key);
            registry.add("tomato.payment-secret", () -> PaymentFixture.KEY);
            registry.add("tomato.gemini.key", () -> "");
        };
    }

	@Bean
	@ServiceConnection
	PostgreSQLContainer postgresContainer() {
		return new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));
	}

	@Bean
	@ServiceConnection(name = "redis")
	GenericContainer<?> redisContainer() {
		return new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine")).withExposedPorts(6379);
	}

}
