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
  lock mode and capacity bounds. Parallel dispatch was tested on 24 December.

M1 authentication and authorization

- POST /api/auth/login accepts email and password for existing active users.
  It returns a token field. Use BCrypt and a one-hour HS256 JWT. Supply
  JWT_SECRET with at least 32 random bytes via the environment. Tests generate
  a temporary key. Never reuse the payment secret.
- Bearer authentication checks current account status and role in PostgreSQL
  on each request. Measure the cost with rider pings. Rider routes check identity.
  OrderActor and OrderStateMachine enforce ownership and transitions.
- Routes default to denied. The payment route uses provider signature verification.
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
  best effort. Dispatch checks rider existence and capacity in PostgreSQL.
- API version 1.0.0 documentation is
  available at /docs via springdoc 3.3.0. JSON lives at /v3/api-docs.
- Annotate new controllers with operation summaries, responses and safe examples.
  Add @SecurityRequirement(name = "bearerAuth") to JWT-protected operations.
  Keep public operations free of JWT requirements. Verify actual permissions
  separately in SecurityConfig. Extend DocumentationTests when adding paths.
- README.md includes the live UUID walkthrough, design reasoning and M2–M4 checks. Keep it and AI_USAGE.md current.

## Progress on 24 December 2026

- M2 uses V3 orders, order_items and order_status_history. Checkout accepts
  restaurant_id, items (name, quantity, unit_price), delivery_location (lat,
  lng). PostgreSQL enforces uniqueness by customer and Idempotency-Key.
  Retry the same normalized payload for 200, changed payload for 409, new 201.
  Prices are client supplied for the hackathon. Payment stays PENDING until the signed webhook succeeds.
- M3 rider pings accept lat and lng and return 204. Use Redis GEO and heartbeats.
  No automatic pruning of expired GEO members yet.
- M4 uses V4 rider_offers and orders.next_dispatch_at. Redis stream
  tomato:dispatch carries work. A PostgreSQL due time recovers lost jobs.
  Default radius 5000 metres. Expiry uses database time. Always lock order
  then rider, both on acceptance and delivery. READY is unchanged by assignment.
- Clean compile and all 31 default tests passed. Run DispatchLoadIT separately
  with ./mvnw -Dtest=DispatchLoadIT test. It uses real Testcontainers stores,
  MockMvc, scheduled dispatch and test-only payment fixtures. No public payment
  bypass. Local runs delivered 300 orders with 100 riders in 13.386 s and
  11.067 s. Test deployed HTTP separately after M6.

### Payments, tracking and support on 24 December 2026

- V5 payment_events enforces unique event and order IDs. PAYMENT_WEBHOOK_SECRET
  is environment-only. Missing configuration returns 503. Verify raw bytes and
  timestamps within 300 seconds. A replay is 409 and must never mutate the order.
- M5 publishes Redis Pub/Sub refresh signals after commit or a successful ping.
  Recompute customer-owned snapshots every ten seconds as a fallback. Close on
  terminal status or JWT expiry. ETA uses distance, stage time and assumed speed.
- M7 accepts order_id and question. Gemini selects a read-only tool when
  GEMINI_API_KEY is configured. Only local code renders facts. Verify source
  gemini on deployment. Offline routing returns source local.
- All 35 default tests passed including HTTP SSE, webhook races and the local
  Gemini provider stub. Live Gemini, external webhook and proxy remain unverified.
  Tests now issue signed requests instead of writing PAID directly.
  DispatchLoadIT delivered 300 orders with 100 moving riders in 17.592 s.

## Mandatory requirements and scoring

- [x] M1 API and auth (10). JWT for CUSTOMER, RESTAURANT, RIDER and ADMIN,
  input validation, one consistent error format, actor hook and OpenAPI at /docs.
  Clean compile and 21 tests passed locally. Recheck on deployment.
- [x] M2 Orders (15). Idempotent creation even under concurrent retries.
  Enforce PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED. Define cancellation
  rules, reject illegal transitions and require successful payment before ACCEPTED.
- [x] M3 Location (10). Handle high-frequency Redis GEO writes and nearest-rider
  queries. Target pings every 5 seconds. Exclude riders silent for 60 seconds.
- [x] M4 Dispatch (20). On READY, queue an offer to the nearest available rider
  within radius. After 30 seconds reject late acceptance and try the next rider.
  Check expiry, ownership and capacity inside the acceptance transaction.
  Use locks and database constraints to prevent double assignment and overcapacity.
  Stress test 300 orders with 100 riders in 2 minutes. Assert zero violations.
- [x] M5 Tracking (15). Customers subscribe to their own order via SSE.
  Stream status, rider location and updated ETA in real time.
- [x] M6 Payments (10). Verify signature, timestamp, order and amount. Reject
  forgeries and replays. Process each event idempotently, including concurrent delivery.
- [x] M7 AI support (10). Use Gemini tool calls to answer “where is my order?”
  and “why is it late?” from real order data. Never invent a status. Classify
  delay reasons for operations.
- [ ] Engineering (10). Local tests and documentation completed. Public repository
  confirmed, created 21 December 2026. Confirm the brief unlock time.
  Smoke-test deployed hooks with the flag enabled and organizer test secret
  configured through the environment. Maintain availability through 31 January 2027.

## Good to have

- [x] G1 Integration tests for dispatch races, including concurrent accepts,
  timeout versus acceptance and competing orders for the last capacity slot.
- [x] G2 Simulator script creating 200 orders and 100 moving riders.

## Bonus (+30 for any working live feature)

- [ ] Batch two orders on one route for one rider.
- [ ] Surge-aware assignment.
- [ ] Rate limiting.

## Walkthrough preparation

Explain how the database prevents double assignment, what happens when a rider
accepts after expiry even if reassignment is delayed, and how location writes
scale. Demonstrate the answers with race tests and simulator results.

## 26 December 2026 — Deployment preparation

- Dockerfile, production profile and docs/DEPLOYMENT.md target one Railway
  replica, Neon TLS and authenticated private Redis. GET / redirects to /docs.
  Public health returns only status. Keep local .env outside the image.
- Dispatch wakes after a committed READY event and at startup. While active
  it polls every 750 ms in prod. The 30-minute recovery sweep is a fallback.
  Revisit cross-replica wake-ups before scaling out.
- Compile, 36 tests and separate DispatchLoadIT passed locally. 300 orders with
  100 riders completed in 36.519 seconds. A separate 512 MiB production smoke
  run peaked at 380.4 MiB. Empty local TLS PostgreSQL 17 migrated through V5.
  Redis GEO, Streams, Pub/Sub, tracking reconnect and graceful shutdown passed.
- Pending hosted verification includes actual Neon migrations, Railway Redis,
  HTTPS and SSE, Gemini, GitHub autodeploy, resource usage and uptime.

## 26 December 2026 — Dispatch retry audit

- The prod-profile DispatchRetryTests uses disposable PostgreSQL and Redis.
  It observes a consumed attempt with an expired heartbeat, then a real location
  request and scheduled offer without touching order status or retry time.
- DispatchQueue now treats a missing deadline as due for unassigned READY rows.
  The fresh-worker regression failed before this change and passed afterward.
  Compilation and all 38 standard tests passed. See docs/DEPLOYMENT.md for
  read-only diagnostics. The specific production incident remains unconfirmed.

## 26 December 2026 — Rider offer retrieval

- RiderOffersHttpTests runs authenticated loopback HTTP with disposable PostgreSQL
  17 and Redis 7.4. All five focused tests passed, including a real 30-second
  deadline and an application restart from UTC to Asia/Kolkata DB sessions.
- GET reads committed PENDING offers for the exact rider while expires_at is
  strictly in the future. Reservations limit new offers only. A stored PENDING
  row can already be past its deadline before the worker labels it EXPIRED.
- No production retrieval defect reproduced. Use the individual-offer query
  in docs/DEPLOYMENT.md to correlate a specific incident with the HTTP request.
- Compile and all 43 regular tests passed. Separate DispatchLoadIT delivered
  300 orders with 100 riders in 9.095 seconds locally, excluding startup.

## 27 December 2026 — G1 and G2 submission checks

- G1 adds a simultaneous claim by the previous rider and the replacement.
  The replacement alone succeeds and only its active count increases.
- G2 runs scripts/simulate.py through real HTTP with 100 moving riders and
  200 orders. Use ./mvnw -Dtest=SimulatorIT test for an isolated run. Python
  3.9+ and Docker are required. Avoid running the simulator against shared data.
- Compile and 44 regular tests passed. DispatchLoadIT completed 300 deliveries
  with 100 riders in 8.101 seconds. SimulatorIT completed 200 unique deliveries
  in 7.55 seconds with two movement rounds. Both timings are local after setup.
- Railway health UP, Swagger and all contracted OpenAPI paths present.
  Unauthenticated order and rider offer reads returned 401. No production
  mutations in this audit. Live Gemini, payment and SSE still need end-to-end
  hosted evidence. See ARCHITECTURE.md for the walkthrough.
