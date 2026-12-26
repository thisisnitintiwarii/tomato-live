# Tomato Live

[Live Swagger UI](https://tomato-live.up.railway.app/docs) · [Architecture guide](ARCHITECTURE.md) · [Deployment](docs/DEPLOYMENT.md) · [Simulator](#simulator)

**India AI Open Round 2 · Backend Engineering Hackathon**

Tomato Live is a food delivery backend built with Java 21 and Spring Boot 4.2.1.
Customers place orders and track delivery. Restaurants manage preparation,
and nearby riders accept time-limited offers.

**M1–M7, G1 and G2.** The order flow now includes signed payment
confirmation, queue-driven offers, customer SSE tracking and order support.
Set the payment secret for the webhook and the Gemini key for model routing.
The local test suite uses generated signing keys and a simulated Gemini endpoint.

[Run locally](#run-locally) · [Live demo](#five-minute-walkthrough) ·
[Architecture](#architecture) · [API](#api-reference) ·
[Orders and dispatch](#orders-and-dispatch) · [Tests](#verification) · [Next milestone](#next-milestone) ·
[Walkthrough questions](#walkthrough-questions)

## Run locally

Use JDK 21 and Docker with the Compose plugin. The repository includes the Maven
Wrapper. The walkthrough commands also use curl and jq.

From the repository root, check the tools and create a local configuration file.
The copy command preserves an existing file.

```sh
java -version
docker compose version
./mvnw -v
cp -n .env.example .env
```

Edit `.env` privately. Use `openssl rand -hex 32` to generate a fresh JWT
signing value and paste it into `JWT_SECRET`. Keep the file, tokens and terminal
history containing credentials out of commits, screenshots and recordings.

| Setting | Value and purpose |
| --- | --- |
| `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD` | Set all three before the first Compose start. The application and PostgreSQL must agree. |
| `DB_HOST`, `DB_PORT` | Default to `localhost` and `5432` when Spring runs on the host. |
| `REDIS_HOST`, `REDIS_PORT` | Default to `localhost` and `6379`. |
| `PORT` | HTTP port, default `8080`. |
| `JWT_SECRET` | Required. Use at least 32 random bytes. Changing it invalidates existing signatures. |
| `PAYMENT_WEBHOOK_SECRET` | Set the organizer's exact test value in the evaluation deployment. Use a separate private value locally. Blank configuration makes the webhook return 503. |
| `GEMINI_API_KEY` | Enables Gemini tool selection. Leave blank for local routing during offline development. |
| `GEMINI_MODEL` | Defaults to `gemini-3.1-flash-lite`. Choose a model with function calling enabled for your account. |
| `EVAL_ENABLED` | Defaults to `false`. Set to `true` for this demo and the evaluation deployment. Enabling it lets anyone create accounts. |
| `EVAL_MAX_RIDERS`, `EVAL_MAX_RESTAURANTS`, `EVAL_MAX_CUSTOMERS` | Default per-request limits of 500, 200 and 1000. These limits do not restrict request frequency. |

Start the data stores, then run Spring Boot in the foreground.

```sh
docker compose up -d --wait
docker compose ps
./mvnw spring-boot:run
```

[Compose](docker-compose.yml) starts PostgreSQL 17 and Redis 7.4 on loopback
ports. Both use named volumes. Spring reads the optional local environment file,
Flyway applies pending migrations and Hibernate validates the mapped tables.
Restart Spring after changing configuration. Stop it with Ctrl+C, then use
`docker compose stop` to stop the stores while retaining data.

## Five-minute walkthrough

**Opening line.** “I’ll create a rider and follow one UUID through PostgreSQL,
a signed token and Redis. Then I’ll show why a rider can still exist in the
database after going offline.”

### 1. Show the running contract

In a second terminal, set the base URL once. Adjust the port if needed.

```sh
base=http://localhost:8080
curl -fsS "$base/actuator/health"
curl -fsS "$base/v3/api-docs" | jq '{info, paths: (.paths | keys)}'
```

Expect aggregate health `UP`. Open [Swagger UI](http://localhost:8080/docs).
The routes come from the running application. If actor creation is missing,
check `EVAL_ENABLED=true` and restart. The Swagger example creates 310 accounts,
so use the smaller request below for a live demo.

### 2. Create three actors without displaying their tokens

```sh
actors=$(curl -fsS "$base/api/eval/actors" \
  -H 'Content-Type: application/json' \
  -d '{"riders":1,"restaurants":1,"customers":1,"near":{"lat":12.9716,"lng":77.5946},"rider_capacity":2}')
printf '%s' "$actors" | jq 'map_values(map(del(.token)))'
rider_id=$(printf '%s' "$actors" | jq -er '.riders[0].id')
unset actors
```

A successful response is HTTP 200. The command removes tokens only from the
display. Every successful call creates fresh accounts. Keep shell tracing off.

### 3. Check Redis immediately

Run this within 60 seconds. The same rider UUID should have a position and a
positive heartbeat lifetime.

```sh
docker compose exec -T redis redis-cli GEOPOS tomato:riders:geo "$rider_id"
docker compose exec -T redis redis-cli TTL "tomato:riders:heartbeat:$rider_id"
```

Redis returns longitude first. The point should be near Bengaluru. The timer
starts during actor creation, so the value can already be below 60.

### 4. Prove the shared identity in PostgreSQL

```sh
docker compose exec -T postgres sh -c \
  'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 -v rider_id="$1"' \
  sh "$rider_id" <<'SQL'
SELECT u.id, u.role, u.is_active, r.capacity, r.active_orders
FROM users u JOIN riders r ON r.id = u.id
WHERE u.id = :'rider_id';
SQL
```

Expect one active RIDER with capacity 2 and zero active orders. The query joins
the two primary keys directly. It also avoids confusing this request with actors
left over from previous demos.

### 5. Show the difference between account status and rider availability

After one minute, repeat the two Redis commands. TTL `-2` means the heartbeat
key has disappeared. The GEO position can still exist. The account is still
active, but `nearbyOnline()` excludes the rider. This distinction matters when
a rider loses connectivity. Use the location API to renew that heartbeat.

For evidence of token acceptance, show `exactContractAndAuthentication()` in
[EvaluationTests](src/test/java/com/tomato/live/EvaluationTests.java). It uses
the issued tokens through Spring Security against real order and offer routes. There is
no public token-inspection endpoint and no need to reveal a live token.

## Architecture

A **feature-based modular monolith** keeps one deployable Spring application.
Each feature owns its data and behavior. A single process makes it easier to
follow a request and use a single PostgreSQL transaction on a small development
machine. Redis remains a separate system with its own failure modes.

```mermaid
flowchart TD
    Client[Client or Swagger UI] --> Security[Spring Security]
    Security --> Payment[Signed payment webhook]
    Payment --> PG
    Security --> Support[Support tools]
    Support --> Lookup[Customer order lookup]
    Security --> Tracking[SSE subscriptions]
    Tracking --> Lookup
    Lookup --> PG
    Lookup --> Redis
    Redis -->|Pub/Sub refresh| Tracking
    Security --> Login[LoginController]
    Security --> Eval[EvaluationController when enabled]
    Security --> OrderAPI[OrderService]
    OrderAPI --> PG
    PG -->|Due READY orders| Queue[DispatchQueue]
    Queue --> Streams[Redis Streams]
    Streams --> Dispatch[DispatchService]
    Dispatch --> Locations
    Dispatch --> PG
    Login --> Users[UserRepository]
    Users --> PG[(PostgreSQL)]
    Login --> JWT[TokenService]
    Eval --> Service[EvaluationService]
    Service --> JWT
    Service -->|JPA persist and flush| PG
    Service --> Locations[RiderLocationService]
    Locations -->|GEO and heartbeat| Redis[(Redis)]
    JWT -->|Account check on token verification| Users
```

### Where to read the code

Start at [TomatoLiveApplication](src/main/java/com/tomato/live/TomatoLiveApplication.java).
Its root package lets Spring discover the feature packages beneath it.

| Question | Source to open | Decision |
| --- | --- | --- |
| Who may call a route? | [SecurityConfig](src/main/java/com/tomato/live/auth/SecurityConfig.java) | Explicit route rules, with unmatched requests denied. |
| How does login work? | [LoginController](src/main/java/com/tomato/live/auth/LoginController.java) and [TokenService](src/main/java/com/tomato/live/auth/TokenService.java) | Both login and evaluation use the same token issuer. |
| What can the evaluator send and receive? | [Request](src/main/java/com/tomato/live/evaluation/EvaluationActorsRequest.java) and [response](src/main/java/com/tomato/live/evaluation/EvaluationActorsResponse.java) | Separate records keep database internals out of JSON. |
| Where is the transaction? | [EvaluationService](src/main/java/com/tomato/live/evaluation/EvaluationService.java) | One transaction covers the batch of users and profiles. |
| How is freshness checked? | [RiderLocationService](src/main/java/com/tomato/live/location/RiderLocationService.java) | Separate searchable positions from expiring heartbeats. |
| What configures the application? | [application.yaml](src/main/resources/application.yaml) and [pom.xml](pom.xml) | Centralize runtime settings and dependency versions. |

### Data model and safeguards

[Flyway V1](src/main/resources/db/migration/V1__create_users.sql) creates
accounts. [V2](src/main/resources/db/migration/V2__create_restaurants_and_riders.sql)
adds the two profile tables. Once a migration has been applied, add a new
version for further changes. Hibernate's `ddl-auto: validate` checks the mappings
at startup. Flyway owns schema changes.

| Table | Stored information | Why it belongs here |
| --- | --- | --- |
| `users` | UUID, name, unique email, password hash, role, active flag and timestamps | All four roles share identity and authentication. Customers and admins need no extra profile today. |
| `riders` | Shared UUID, capacity, active order count and creation time | PostgreSQL enforces positive capacity and `0 ≤ active_orders ≤ capacity`. |
| `restaurants` | Shared UUID, name, latitude, longitude and creation time | Stable coordinates use `NUMERIC(9,6)` with range checks and Java `BigDecimal`. |

- [User](src/main/java/com/tomato/live/user/User.java) gets a Hibernate-generated
  UUID. `@Enumerated(STRING)` stores role names, so changing enum order preserves
  their meaning. Hibernate manages creation and update timestamps.
- [Rider](src/main/java/com/tomato/live/rider/Rider.java) and
  [Restaurant](src/main/java/com/tomato/live/restaurant/Restaurant.java) use
  `@OneToOne`, `@MapsId` and `@JoinColumn(name = "id")`. A profile's primary key
  also references its user. Constructors check the role. The foreign key alone
  only guarantees the user exists.
- Protected no-argument constructors let JPA instantiate entities. Controlled
  methods such as `assignOrder()` and `releaseOrder()` protect count boundaries.
  Lazy associations defer account loading. With Open Session in View disabled,
  load needed relationships inside the transaction and return DTOs.
- [RiderRepository](src/main/java/com/tomato/live/rider/RiderRepository.java)
  exposes `findForUpdateById()`. Its pessimistic write lock lasts until the
  caller's transaction completes. Two workers competing for one remaining
  slot must check and update capacity inside that same transaction.

### Login, JWTs and authorization

1. Login validates the email and password. BCrypt compares the supplied password
   with the stored hash. An unknown email still triggers a dummy BCrypt check
   and receives the same error as a wrong password. The hash has no public
   getter and is excluded from JSON.
2. For an active account, the server signs the encoded JWT header and payload
   using HS256. Claims include issuer `tomato-live`, user UUID in `sub`, role,
   issue time and expiration. The signing key stays on the server. Anyone holding
   the token can read its payload, so it contains no password or password hash.
3. A bearer request supplies `Authorization: Bearer <jwt>`. Spring validates
   the signature, issuer and lifetime. Changing the role in the payload invalidates
   the signature. The decoder also checks the current user and role in PostgreSQL.
   This catches deactivation and role changes at the cost of a read per request.
4. Spring maps `RIDER` to `ROLE_RIDER`. The rider route rule also compares the
   path UUID with the signed subject. This prevents one rider using another's
   ID. OrderActor checks ownership against the stored order.

The application uses stateless bearer authentication. It stores no login session.
CSRF protection is disabled for this header-based design. Revisit that choice
before introducing browser-managed authentication cookies.

### What happens during actor creation?

1. `@ConditionalOnProperty` registers the controller and service only when enabled.
   Security permits exactly the evaluation POST in that mode.
2. `@Valid` checks the request and nested coordinates. Strict deserializers
   reject quoted numbers and fractional counts. The service enforces count
   limits before writing anything.
3. Each user gets a UUID-based synthetic email. A random password is hashed
   once when the evaluation service starts and discarded. Synthetic accounts
   share that hash and receive individual JWTs. This avoids hundreds of BCrypt
   calls. It is only appropriate for synthetic accounts.
4. Riders start with zero active orders. Restaurants and riders receive points
   within approximately 500 metres. A random angle chooses direction. Using
   `498 × sqrt(random)` spreads points across the disk without crowding the
   centre. Longitude wraps at the date line and latitude stays within bounds.
5. Hibernate groups compatible inserts in batches of up to 50. `flush()` sends
   pending SQL before contacting Redis so most constraint failures surface early.
   The transaction is still open.
6. Redis receives one multi-member GEO write and individual 60-second heartbeat
   writes in a pipeline. This reduces round trips. Spring commits PostgreSQL
   before the controller sends the response.

**Failure case.** A Redis write failure raises HTTP 503 and triggers database
rollback. A rollback callback attempts to delete partial Redis writes. A crash
or Redis outage can prevent cleanup. Redis entries can also become visible
before PostgreSQL commits. Dispatch verifies the rider in PostgreSQL
before assigning work. An expired heartbeat excludes a leftover GEO member,
but the member still consumes index space.

**Search case.** `nearbyOnline()` uses a distance-sorted GEO search, then reads
the candidate heartbeat keys together with `MGET`. Filtering before choosing
the nearest rider prevents an expired nearby entry from hiding a live one.
Online status alone says nothing about remaining capacity.

## API reference

| Method and path | Access and result |
| --- | --- |
| `GET /docs` | Public redirect to Swagger UI. |
| `GET /v3/api-docs` | Public [OpenAPI JSON](http://localhost:8080/v3/api-docs), API version 1.0.0. |
| `GET /actuator/health` | Public aggregate status with component details hidden. |
| `POST /api/auth/login` | Public. Requires an existing active account with a known password. |
| `POST /api/eval/actors` | Public only when enabled. Hidden from the specification when disabled. |

[OpenApiConfig](src/main/java/com/tomato/live/docs/OpenApiConfig.java) defines
the bearer scheme. In Swagger **Authorize**, paste only the raw token. Swagger
adds the prefix for operations marked as protected. Spring Security enforces
access independently. The operations above need no token when enabled.

### Login

Send JSON with `email` and `password`. The password must fit within 72 UTF-8
bytes. HTTP 200 returns `{"token":"<jwt>"}` valid for one hour. There is no
registration or refresh endpoint. On a fresh database use evaluation mode.
The generated actors have no known login password.

### Evaluation contract

The organizer's example request creates 310 users, 100 rider profiles and
10 restaurant profiles, for a total of 420 PostgreSQL rows.

```json
{
  "riders": 100,
  "restaurants": 10,
  "customers": 200,
  "near": {"lat": 12.9716, "lng": 77.5946},
  "rider_capacity": 2
}
```

Counts must be non-negative integers. Zero is valid for each role. Capacity
must be a positive integer. Longitude ranges from −180 to 180 and latitude
from −90 to 90. Requests with riders require latitude within ±85.05112878 for
Redis GEO. The endpoint cannot issue admin accounts.

HTTP 200 returns the following structure, abbreviated to one entry per role.
The token strings below are placeholders. No wrapper or Bearer prefix is added.

```json
{
  "riders": [{"id":"cb04087b-172a-4b17-91b3-83ea7840533c","token":"<rider-jwt>","capacity":2}],
  "restaurants": [{"id":"37c04589-eec9-4be1-b419-862b2a131bbe","token":"<restaurant-jwt>"}],
  "customers": [{"id":"243af886-9a20-4463-a9aa-0bc20038d865","token":"<customer-jwt>"}]
}
```

## Orders and dispatch

The following operations require a JWT. In Swagger, authorize as the actor for
each step. Obtain IDs and tokens from one evaluation response. Use the restaurant
UUID from that response in place of the example UUID below.

| Method and path | Actor and behavior |
| --- | --- |
| `POST /api/orders` | Customer. Supply `Idempotency-Key`. Returns 201 for a new order and 200 for an identical retry. |
| `GET /api/orders/:id` | Owning customer or restaurant, assigned rider or admin. |
| `POST /api/orders/:id/status` | Authorized actor sends a target such as `{"status":"CANCELLED"}`. |
| `POST /api/riders/:id/location` | Rider sends `{"lat":12.9716,"lng":77.5946}` every five seconds. Success is 204 with no body. |
| `GET /api/riders/:id/offers` | Rider receives `{"offers":[{"offer_id":"...","order_id":"..."}]}`. Empty results use an empty array. |
| `POST /api/riders/:id/offers/:offerId/accept` | Offered rider sends no body. Success returns the order, still READY until pickup. |

### M2 — Repeat a checkout safely

Use a fresh key such as `checkout-demo-1` and send this body twice.

```json
{
  "restaurant_id": "37c04589-eec9-4be1-b419-862b2a131bbe",
  "items": [
    {"name": "Meal", "quantity": 2, "unit_price": 200},
    {"name": "Tea", "quantity": 1, "unit_price": 50}
  ],
  "delivery_location": {"lat": 12.9716, "lng": 77.5946}
}
```

Both requests return the same order ID. The initial response has the form
`{"id":"6434f918-ba9a-448a-93c1-f295a93c19ff","status":"PLACED","total":450.00}`.
The server derives the customer from the JWT and sums quantities times prices
using BigDecimal. The evaluator supplies prices because there is no menu.
A production checkout would use trusted restaurant prices.

[OrderService](src/main/java/com/tomato/live/order/OrderService.java) normalizes
decimal scales and field order before hashing the request. Item sequence matters.
A changed payload with the same customer and key returns 409. Replaying an
unchanged request returns the existing order's current status.
[V3](src/main/resources/db/migration/V3__create_orders.sql) enforces a unique
customer/key pair. If two inserts race, PostgreSQL allows one. The other reads
the winner. Items and status history share the transaction, so rollback also
frees the key. JDBC handles the conditional insert and batches. JPA handles
locked order updates.

[OrderStateMachine](src/main/java/com/tomato/live/order/OrderStateMachine.java)
checks ownership, legal transitions, role and payment while the row is locked.

| Current | Next | Who can do it |
| --- | --- | --- |
| PLACED | ACCEPTED | Owning restaurant, only after payment |
| PLACED | CANCELLED | Owning customer or restaurant |
| ACCEPTED | CANCELLED | Owning restaurant or admin. Payment history is retained. |
| ACCEPTED | READY | Owning restaurant |
| READY | PICKED_UP | Assigned rider |
| PICKED_UP | DELIVERED | Assigned rider. The transaction frees one capacity slot. |

DELIVERED and CANCELLED are terminal. Unauthorized access returns 403. Invalid
transitions and unpaid acceptance return 409. Only the signed payment webhook
can mark an order paid. Refunds are outside this flow.

### M3 — Location freshness

The JWT subject must match the path ID. Each update refreshes GEO and the
60-second heartbeat. The body uses latitude then longitude, while Redis takes
longitude first. Search filters missing heartbeats. Stale GEO members still
use memory. Periodic index cleanup remains a maintenance improvement.

### M4 — From READY to an assigned rider

1. READY makes the order immediately due in PostgreSQL. [DispatchQueue](src/main/java/com/tomato/live/dispatch/DispatchQueue.java)
   wakes after commit and checks due rows while work remains (250 ms locally,
   750 ms in production). It scans on startup and every 30 minutes for recovery.
   Each pass publishes up to 100 IDs to the Redis stream
   `tomato:dispatch`. A five-second retry time covers a lost publish, worker
   failure or empty search. Duplicate deliveries are safe to process.
2. [DispatchService](src/main/java/com/tomato/live/dispatch/DispatchService.java)
   locks the order, checks that it still needs a rider, then searches around
   the restaurant within `DISPATCH_RADIUS_METERS` (default 5000). It favors
   the nearest untried online rider. Active deliveries and live offers use
   available slots. Once all have been tried, the oldest attempt gets priority.
3. [V4](src/main/resources/db/migration/V4__dispatch.sql) permits a single
   pending or accepted offer per order. Each offer has a 30-second database
   deadline. At expiry the worker retires it and looks for the next rider.
4. Acceptance locks the order then the rider, rechecks capacity, heartbeat,
   ownership and expiry, and updates both records in one transaction. Delivery
   uses the same lock order. The order retains its rider for history.

#### Why a stored offer may be missing from GET

[DispatchService.offers](src/main/java/com/tomato/live/dispatch/DispatchService.java)
reads committed PostgreSQL rows for the authenticated rider. A slot reserved by
a live offer limits **new** offers. Retrieval checks only ownership, PENDING
status and the database deadline. An offer stops appearing at its deadline,
even when the worker has yet to change its status to EXPIRED.

For manual testing, poll the rider's offers as soon as the order becomes READY.
The 30 seconds start when PostgreSQL creates the offer. Opening Swagger UI or
fetching the list does not restart the timer. Compare the exact rider and offer
IDs with [the read-only diagnostic query](docs/DEPLOYMENT.md#check-an-individual-offer).

### M6 — Signed payment webhook

`POST /api/payments/webhook` accepts a provider signature instead of a customer
JWT. The header is `X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256>`.
The provider signs the exact timestamp, a dot and the original body bytes.

```json
{
  "id": "evt-demo-001",
  "type": "payment.succeeded",
  "data": {"order_id":"6434f918-ba9a-448a-93c1-f295a93c19ff","amount":450}
}
```

[PaymentService](src/main/java/com/tomato/live/payment/PaymentService.java)
rejects malformed signatures and timestamps more than five minutes in either
direction. It compares MAC bytes before parsing JSON. Adding even a newline
after signing invalidates the signature. A valid signature alone cannot confirm
the wrong amount. The server locks the order and compares the amount to its
stored total in the same currency units.

[V5](src/main/resources/db/migration/V5__payment_events.sql) makes both event
ID and order ID unique. A transaction records the event and marks the order
PAID together. The order stays PLACED until the restaurant accepts it.
The first success returns 200 with no body. Replays, wrong amounts and closed
orders return 409. Invalid signatures return 401 and unknown orders return 404.
The [test provider](src/test/java/com/tomato/live/PaymentFixture.java) shows
how to sign bytes using a temporary key without exposing a deployment secret.

### M5 — Customer tracking

Open the stream with a customer token for an order that customer owns.
The shell variables below are placeholders for values held in memory.

```sh
curl -N -H "Authorization: Bearer $CUSTOMER_TOKEN" -H 'Accept: text/event-stream' \
  "$base/api/orders/$ORDER_ID/track"
```

The first `order` event is a snapshot. It includes `id`, `status`, `total`,
`payment_status`, `rider_id`, `rider_location`, `eta_seconds` and `stage_since`.
The [tracking bus](src/main/java/com/tomato/live/tracking/TrackingBus.java)
publishes order identifiers after database commits and rider identifiers after
location writes. Each instance refreshes matching clients. A ten-second refresh
also catches missed signals and stale heartbeats. Reconnecting fetches the
latest snapshot. This stream does not replay every historical transition.

[OrderLookup](src/main/java/com/tomato/live/tracking/OrderLookup.java) verifies
ownership, checks the rider heartbeat and calculates an approximate ETA. A paid
PLACED order budgets 20 minutes before readiness, ACCEPTED budgets 15, and
elapsed stage time reduces that component. Allow five minutes for an unassigned
pickup. Once assigned, estimate rider-to-restaurant and restaurant-to-customer
travel. After pickup only the remaining customer leg counts. The calculation
uses great-circle distance, a 25% road allowance and 20 km/h. It has no traffic
feed. Unpaid, cancelled or missing assigned-rider positions produce a null ETA.
Delivery sends zero. Terminal events hide rider position and close the stream.

### M7 — Grounded order support

Send the owning customer's token to `POST /api/support/ask` with JSON such as

```json
{"order_id":"6434f918-ba9a-448a-93c1-f295a93c19ff","question":"Why is my order late?"}
```

[GeminiRouter](src/main/java/com/tomato/live/support/GeminiRouter.java) sends
the question and two function declarations to Gemini. Keep sensitive data out
of questions. Neither function accepts an order ID. [SupportService](src/main/java/com/tomato/live/support/SupportService.java)
checks ownership before routing and uses the authenticated order lookup.
It renders the answer from server data and ignores provider prose. The response
contains `answer`, `status`, `eta_seconds`, `rider_location`, `delay_reason` and
`source`. Source `gemini` means a recognized model tool call. Source `local`
means a missing key, provider failure or unusable call triggered local routing.

| Operational label | Evidence |
| --- | --- |
| PAYMENT_PENDING | Waiting for payment confirmation |
| RESTAURANT_ACCEPTANCE | Five minutes since payment with no acceptance |
| PREPARATION | At least 15 minutes in ACCEPTED |
| DISPATCH / PICKUP | At least five minutes READY without / with an assigned rider |
| IN_TRANSIT | At least 30 minutes since pickup |
| LOCATION_UNAVAILABLE | No fresh position for an assigned rider |
| NONE | Terminal order or no current delay threshold reached |

These are stage indicators. They do not establish a cause such as traffic.
An order with no fresh position can still have a known database status.

### Errors and troubleshooting

[ApiErrors](src/main/java/com/tomato/live/auth/ApiErrors.java) uses a numeric
status and a message, for example `{"status":400,"message":"Invalid request"}`.

| Symptom | What to check |
| --- | --- |
| Startup fails during configuration | Run from the project root. Verify the signing value and database settings without printing them. |
| PostgreSQL rejects credentials after editing the environment | An existing volume retains its initialized database accounts. Reconcile the application settings with those accounts. |
| 400 on actor creation | Check exact field names, numeric types, count limits and coordinates. |
| 401 | Check credentials, token expiry, account status or a disabled evaluation route. |
| 403 | A valid identity can still lack the required role or own a different resource. |
| 503 during rider creation | Check `docker compose ps` and `docker compose exec redis redis-cli PING`. |
| GEO contains a rider but search excludes it | Check heartbeat TTL. Raw GEO queries include stale positions. |

## Verification

Run the full suite before the walkthrough. Tests start dedicated PostgreSQL and
Redis containers through Testcontainers. Docker must be available. The normal
Compose stack can be stopped to conserve memory.

```sh
./mvnw clean compile
./mvnw test
./mvnw -Dtest=EvaluationTests#exactContractAndAuthentication test
```

| Evidence | What to explain |
| --- | --- |
| [Startup](src/test/java/com/tomato/live/TomatoLiveApplicationTests.java) | Spring can start against the migrated schema. |
| [Persistence](src/test/java/com/tomato/live/ProfileRepositoryTests.java) | Reloading after clearing the persistence context checks actual shared IDs, precision, password exclusion, lock mode and bounds. |
| [Authentication](src/test/java/com/tomato/live/AuthenticationTests.java) | Tampered and expired JWTs, disabled accounts, role checks, rider identity and disabled evaluation mode. |
| [Evaluation](src/test/java/com/tomato/live/EvaluationTests.java) | Exact response fields, token use, geographic limits, concurrent requests, heartbeat filtering and rollback when Redis fails. |
| [Documentation](src/test/java/com/tomato/live/DocumentationTests.java) | HTTP redirects, Swagger assets, generated schema and bearer scheme. |

The heartbeat test verifies a bounded TTL and deletes the key to simulate
expiry. The rollback test deliberately gives the GEO key the wrong Redis type.
A cleanup warning is expected in that test. The large batch test creates 100
riders, 10 restaurants and 300 customers. Its local timing measures account
creation only.

Run the focused race tests and the separate load test with Docker available.

```sh
./mvnw -Dtest=OrderFlowTests test
./mvnw -Dtest=RiderOffersHttpTests test
./mvnw -Dtest=DispatchLoadIT test
```

[OrderFlowTests](src/test/java/com/tomato/live/OrderFlowTests.java) races
simultaneous retries, cancellation versus acceptance, duplicate offer
acceptance, reassignment and competing orders for the last slot. The timeout
test advances the stored deadline to avoid waiting 30 seconds.

[RiderOffersHttpTests](src/test/java/com/tomato/live/RiderOffersHttpTests.java)
uses HTTP and real JWTs with isolated PostgreSQL and Redis. It waits out a
real 30-second deadline, checks ownership and reservation limits, and restarts
the application with the same stores and signing key.

[DispatchLoadIT](src/test/java/com/tomato/live/DispatchLoadIT.java) runs 300
orders with 100 moving riders and eight request workers. It uses MockMvc,
the real scheduler and isolated PostgreSQL and Redis containers. Each checkout
uses a signed webhook through the actual payment controller. It checks a two-minute budget,
one matching accepted offer per delivery and zero remaining active orders.
This excludes external network latency. The real HTTP SSE test verifies
payment, acceptance, assignment, movement, ETA change and delivery. The
[Gemini stub test](src/test/java/com/tomato/live/support/GeminiRouterTests.java)
verifies tool selection and fallback without sending customer data externally.

## Simulator

Run G2 from the repository root with Docker, JDK 21 and Python 3.9+ on PATH.
No Python packages or manually configured keys are required for this command.

```sh
./mvnw -Dtest=SimulatorIT test
```

This starts a temporary server with the production profile, isolated PostgreSQL
and Redis containers and a generated webhook secret. It runs
[scripts/simulate.py](scripts/simulate.py) over real HTTP, then checks the
database for 200 paid deliveries with matching accepted offers and 100 riders
with no active orders. The disposable database runs without TLS.

To target your own isolated test backend, enable `EVAL_ENABLED` and export
`PAYMENT_WEBHOOK_SECRET` in the shell to match the server. The script reads
the environment directly. It does not load .env. Run one command per fresh
test environment to prevent earlier riders competing for new offers.

```sh
python3 scripts/simulate.py --base-url http://127.0.0.1:8080
```

The script creates 100 unique riders, 10 restaurants and 200 customers via
the evaluation hook. Four location workers move riders around Bengaluru at
five-second intervals. Eight workers create orders, sign payments and advance
the order state. They poll rider offers, accept matches for this run and
complete pickup and delivery. The run requires at least two movement rounds
and fails on unexpected HTTP results, duplicate deliveries or a time overrun.
Use `--orders 300 --timeout 120` for a larger run. Timing begins after actor
creation. Movement models nearby traffic and deliveries are accelerated.

**The standalone script writes real records to its target.** Use a disposable
instance. Running it against a shared deployment can interfere with other users.

## Next milestone

Verify the deployment with its configured webhook secret and Gemini key.
Check that the reverse proxy forwards SSE events without buffering, and verify
a support response with source `gemini` before the evaluator walkthrough.
Monitor service availability through 31 January 2027. Route batching, surge-aware assignment and rate limiting are optional and remain outside this release.

## Walkthrough questions

**Why verify bytes before parsing?** The signer authenticates the exact byte
sequence. Reformatting JSON can change that sequence. A time window limits
old deliveries and the event table blocks repeats inside the window.

**What if a tracking notification is missed?** Every notification prompts a
new lookup. The ten-second refresh also fetches current state, so an old
location expires even if no new events arrive.

**What stops the AI inventing a status?** The model can only select a known
function. The authenticated server supplies the order ID, reads the record and
constructs the answer. It ignores free-form provider statements about the order.


**How do you prevent double assignment?** A lock on one rider cannot protect
two different riders competing for one order. Lock the order first and check
its assignment. Lock the rider next so two orders cannot consume the same
remaining slot. The unique offer index and capacity checks back up these rules.

**Can a late rider accept before the worker runs?** No. The conditional SQL
update compares the deadline with PostgreSQL's clock_timestamp() after waiting
for locks. Transaction start time would miss time spent blocked.

**How will location writes scale?** At one ping every five seconds, 100 riders
average 20 pings per second. Measure bursts as well as the average. GEO updates
replace a member's position and the heartbeat renews freshness. Measure the
PostgreSQL account lookup on each bearer request as well as Redis latency.

**What did AI help with, and how did you verify it?** Use the
[AI usage log](AI_USAGE.md) alongside the source and tests. Demonstrate one
failure path, such as the forced Redis error, and explain the remaining
cross-store risk. The [project checklist](AGENTS.md) tracks the fixed contracts
and outstanding work.
