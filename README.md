# Tomato Live

Tomato Live is a food delivery backend for the India AI Open Round 2 hackathon.
The current Spring Boot application supports account login, evaluation actor
creation and initial rider locations. PostgreSQL stores identities and profiles.
Redis stores rider positions and 60-second heartbeats.

## Run locally

Use Java 21 and Docker with Compose. The Maven Wrapper is included.

1. If you have no local environment file, run `cp -n .env.example .env`.
2. Set `POSTGRES_DB`, `POSTGRES_USER` and `POSTGRES_PASSWORD` in `.env`.
   Generate a private signing value with `openssl rand -hex 32` and set it as
   `JWT_SECRET`. Keep the file private.
3. Leave `EVAL_ENABLED=false` for normal use. Set it to `true` on an evaluation
   instance to allow anonymous actor creation. Restart after changing it.

```sh
docker compose up -d --wait
./mvnw spring-boot:run
```

The defaults use port 8080 for HTTP, 5432 for PostgreSQL and 6379 for Redis.
Flyway applies migrations at startup and Hibernate validates the schema.

## Explore the API

Open [Swagger UI](http://localhost:8080/docs) or download the
[OpenAPI JSON](http://localhost:8080/v3/api-docs). Both are public.
The documentation version is 1.0.0. Use the configured PORT if different.

| Method | Path | Purpose |
| --- | --- | --- |
| GET | `/actuator/health` | Check aggregate service health |
| POST | `/api/auth/login` | Exchange an active account's email and password for a one-hour JWT |
| POST | `/api/eval/actors` | Create test accounts and issue JWTs when evaluation mode is enabled |

For a new database, enable evaluation mode to generate accounts. Each execution
creates new records. Start with small counts when using **Try it out**.

```json
{
  "riders": 1,
  "restaurants": 1,
  "customers": 1,
  "near": {"lat": 12.9716, "lng": 77.5946},
  "rider_capacity": 2
}
```

A successful response contains three arrays named `riders`, `restaurants` and
`customers`. Each entry contains an `id` and raw `token`. Riders also have
`capacity`. Keep tokens private. The default per-request limits are 500 riders,
200 restaurants and 1000 customers. Requests with riders must use a latitude
between -85.05112878 and 85.05112878 degrees.

In Swagger UI, select **Authorize** and paste just the token. Swagger adds the
Bearer prefix for operations marked as protected. The operations listed above
are public. Authorization in Swagger does not change server permissions.

Validation and authentication errors use the same structure, for example
`{"status":400,"message":"Invalid request"}`. Invalid credentials return 401.
A valid account without permission receives 403 on protected routes.

## Verify

```sh
curl -fsSL http://localhost:8080/docs > /dev/null
curl -fsS http://localhost:8080/v3/api-docs
./mvnw test
```

Tests use disposable PostgreSQL and Redis instances through Testcontainers.
Docker must be running. See the [AI usage log](AI_USAGE.md) for development notes.
