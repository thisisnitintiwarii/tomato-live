# Tomato Live

India AI Open Round 2 Backend Engineering Hackathon. Public repository at
https://github.com/thisisnitintiwarii/tomato-live. Nitin knows Java, Spring Boot,
JPA, Oracle and Liquibase and needs to explain every line in an AI walkthrough.
Keep local development practical on an 8 GB Mac.

Finish development by 25 December 2026. Reserve 26 December for buffer and
interview preparation. Submit on 27 December. Keep deployment available
through 31 January 2027.

## Architecture

Use a feature-based modular monolith under `com.tomato.live`. Keep each feature's
entities, repositories and services together. Use Java 21, Spring Boot 4.2.1,
Maven Wrapper, Spring MVC, Spring Data JPA, Spring Security and JWT.
PostgreSQL 17 is the transactional source of truth. Flyway owns schema changes.
Add migrations for changes to applied schemas. Hibernate validates mappings.
Use shared UUID primary keys with `@MapsId` for rider and restaurant profiles.
Redis 7.4 handles GEO searches, location updates, asynchronous dispatch via
Streams and realtime notifications via Pub/Sub. Use SSE for clients and Gemini
for support. Use Docker Compose locally and JUnit with Testcontainers for tests.

## Development rules

- Inspect existing files first and preserve working behavior. Explain architecture
  before implementation. Work one module at a time in simple English.
- Explain important annotations and methods and include interview questions
  after each major module. Keep code easy to explain and maintain.
- Run `./mvnw compile` and `./mvnw test` after changes, including relevant
  integration tests. Docker is required for Testcontainers.
- Update this file as features land. Record evidence and remaining gaps.
  Never infer completion from configuration or dependencies alone.
- Never commit credentials or secrets. Keep local values out of documentation,
  logs and examples. Never push without explicit permission.

## Fixed evaluation contract

Preserve these methods, paths, headers and field names exactly. Colon segments
are path variables. Never add response wrappers.

```text
POST /api/orders
Header: Idempotency-Key

POST /api/orders/:id/status
POST /api/riders/:id/location
POST /api/riders/:id/offers/:offerId/accept
GET /api/orders/:id
GET /api/orders/:id/track
GET /api/riders/:id/offers
POST /api/payments/webhook
POST /api/support/ask
POST /api/eval/actors
```

Serve OpenAPI documentation at `/docs`. Order JSON includes `id`, `status` and `total`.

Use SSE for GET /api/orders/:id/track. Return only the requested rider's offers.
Gate POST /api/eval/actors with an environment flag. Default it off and enable
it on the evaluation deployment. Honor requested counts, location and capacity.

Example evaluation actor request

```json
{
  "riders": 100,
  "restaurants": 10,
  "customers": 200,
  "near": {"lat": 12.9716, "lng": 77.5946},
  "rider_capacity": 2
}
```

Evaluation actor response

```json
{
  "riders": [{"id": "...", "token": "...", "capacity": 2}],
  "restaurants": [{"id": "...", "token": "..."}],
  "customers": [{"id": "...", "token": "..."}]
}
```

Offers response

```json
{"offers": [{"offer_id": "...", "order_id": "..."}]}
```

Payment webhook body

```json
{
  "id": "...",
  "type": "payment.succeeded",
  "data": {"order_id": "...", "amount": 450}
}
```

`X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256>`

Sign the exact timestamp followed by a literal dot and the raw request body
bytes. Never reserialize the JSON for verification. Supply the organizer's
test secret through environment variables only.

## Progress on 21 December 2026

Verified in source at baseline 8fe31ef

- Boot entry point, Maven Wrapper, Compose with persistent PostgreSQL and Redis,
  environment configuration, .env.example, HikariCP, Actuator and Flyway.
- V1 defines users, unique email and four roles. V2 defines shared profile IDs,
  coordinate bounds, positive capacity and active orders between zero and capacity.
- Context smoke test and Testcontainers configuration. Baseline uses latest tags.
  Nitin previously observed healthy services. Recheck runtime health when needed.

Verified after the persistence module

- [x] Role, User, Rider, Restaurant and Spring Data repositories in user, rider
  and restaurant packages. UserRepository supports findByEmail and existsByEmail.
- [x] RiderRepository.findForUpdateById uses PESSIMISTIC_WRITE inside a caller
  transaction. Rider.assignOrder and releaseOrder enforce count bounds.
- [x] ./mvnw clean compile and ./mvnw test passed. All six tests passed with
  Compose-matched Testcontainers, V1/V2 and Hibernate schema validation.
  Coverage includes shared IDs, coordinates, email checks, JSON hash exclusion,
  lock mode and capacity bounds. Parallel dispatch remains untested.

M1 authentication and authorization

- POST /api/auth/login accepts email and password for existing active users.
  It returns a token field. Use BCrypt and a one-hour HS256 JWT. Supply
  JWT_SECRET with at least 32 random bytes via the environment. Tests generate
  a temporary key. Never reuse the payment secret.
- Bearer authentication checks current account status and role in PostgreSQL
  on each request. Measure the cost with rider pings. Rider routes check identity.
  Order ownership and transition-specific authorization must be enforced in M2.
- Routes default to denied. Add webhook-specific signature checks in M6.
- [x] Evaluation hook implemented. EVAL_ENABLED defaults to false. Enable only
  on evaluation instances. EVAL_MAX_RIDERS, EVAL_MAX_RESTAURANTS and
  EVAL_MAX_CUSTOMERS default to 500, 200 and 1000 respectively.
- [x] JWT actor creation, concurrent requests, exact fields, disabled access,
  Redis initialization and rollback covered. Clean compile and 17 tests passed.
  MockMvc measured 160 ms and 622 ms for 100 riders, 10 restaurants and
  300 customers on separate runs. These are local samples, not a load test.
- RiderLocationService accepts longitude first. Require |latitude| <= 85.05112878
  for rider generation. Use nearbyOnline to exclude expired heartbeats. GEO
  members persist. PostgreSQL and Redis are not atomic. Rollback cleanup is
  best effort. Recheck rider existence in PostgreSQL during future dispatch.
- M3 still needs authenticated ping API and load testing. API version 1.0.0 documentation is
  available at /docs via springdoc 3.3.0. JSON lives at /v3/api-docs.
- Annotate new controllers with operation summaries, responses and safe examples.
  Add @SecurityRequirement(name = "bearerAuth") to JWT-protected operations.
  Keep public operations free of JWT requirements. Verify actual permissions
  separately in SecurityConfig. Extend DocumentationTests when adding paths.
- README.md and AI_USAGE.md started. Update both as modules land.

## Mandatory requirements and scoring

- [x] M1 API and auth (10). JWT for CUSTOMER, RESTAURANT, RIDER and ADMIN,
  input validation, one consistent error format, actor hook and OpenAPI at /docs.
  Clean compile and 21 tests passed locally. Recheck on deployment.
- [ ] M2 Orders (15). Idempotent creation even under concurrent retries.
  Enforce PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED. Define cancellation
  rules, reject illegal transitions and require successful payment before ACCEPTED.
- [ ] M3 Location (10). Handle high-frequency Redis GEO writes and nearest-rider
  queries. Target pings every 5 seconds. Exclude riders silent for 60 seconds.
- [ ] M4 Dispatch (20). On READY, queue an offer to the nearest available rider
  within radius. After 30 seconds reject late acceptance and try the next rider.
  Check expiry, ownership and capacity inside the acceptance transaction.
  Use locks and database constraints to prevent double assignment and overcapacity.
  Stress test 300 orders with 100 riders in 2 minutes. Assert zero violations.
- [ ] M5 Tracking (15). Customers subscribe to their own order via SSE.
  Stream status, rider location and updated ETA in real time.
- [ ] M6 Payments (10). Verify signature, timestamp, order and amount. Reject
  forgeries and replays. Process each event idempotently, including concurrent delivery.
- [ ] M7 AI support (10). Use Gemini tool calls to answer “where is my order?”
  and “why is it late?” from real order data. Never invent a status. Classify
  delay reasons for operations.
- [ ] Engineering (10). Verify tests, documentation and deployment. Complete
  README.md, ARCHITECTURE.md, AI usage log and .env.example review.
  Verify the GitHub repository is public and was created after the brief unlocked.
  Smoke-test deployed hooks with the flag enabled and organizer test secret
  configured through the environment. Maintain availability through 31 January 2027.

## Good to have

- [ ] G1 Integration tests for dispatch races, including concurrent accepts,
  timeout versus acceptance and competing orders for the last capacity slot.
- [ ] G2 Simulator script creating 200 orders and 100 moving riders.

## Bonus (+30 for any working live feature)

- [ ] Batch two orders on one route for one rider.
- [ ] Surge-aware assignment.
- [ ] Rate limiting.

## Walkthrough preparation

Explain how the database prevents double assignment, what happens when a rider
accepts after expiry even if reassignment is delayed, and how location writes
scale. Demonstrate the answers with race tests and simulator results.
