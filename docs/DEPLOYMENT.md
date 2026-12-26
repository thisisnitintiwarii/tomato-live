# Deploy Tomato Live on Railway

Use one backend replica, one Railway Redis service and a dedicated Neon PostgreSQL 17 database. Swagger UI is the public interface. The backend serves the API and the dispatch worker together.

## 1. Prepare the services

1. In Neon, create an empty database in a region close to the backend. In Connect, disable connection pooling and copy the **direct** host, database, role and password separately. The role needs permission to create tables in the public schema. Flyway migrates on startup, then Hibernate validates the mappings. Start with an empty database and keep it across redeploys.
2. Add [Railway Redis](https://docs.railway.com/databases/redis) in the same project and environment. Name the service exactly `Redis`. Check that its `REDIS_URL` uses authentication and the private Railway host. Keep Redis private. If the service name differs, change the reference below using Railway's variable picker.
3. Generate a private JWT key locally with `openssl rand -hex 32`. Save the output securely and reuse it across deploys. Changing it invalidates existing tokens.
4. Get the Gemini API key from Google AI Studio. Confirm the selected model is available to that project. Use the organizer's exact test signing secret for payments. Keep these values separate and out of Git, screenshots and logs.

## 2. Configure the backend

Connect the GitHub repository to a Railway service using the branch containing the Dockerfile. Use the repository root, automatic Dockerfile detection and no custom build or start command. Configure the service before deploying. [GitHub autodeploys](https://docs.railway.com/deployments/github-autodeploys) follow pushes to the connected branch. Local edits have no effect until pushed.

Paste this into the **backend** Variables → Raw Editor. Replace all angle-bracket placeholders. Keep the [Redis reference](https://docs.railway.com/variables) intact. Use the plain Neon host without a scheme, username or port. Use the actual password in its own field.

```dotenv
SPRING_PROFILES_ACTIVE=prod
SPRING_DATASOURCE_URL=jdbc:postgresql://<NEON_DIRECT_HOST>:5432/<NEON_DATABASE>?sslmode=verify-full&sslrootcert=/etc/ssl/certs/ca-certificates.crt
SPRING_DATASOURCE_USERNAME=<NEON_ROLE>
SPRING_DATASOURCE_PASSWORD=<NEON_PASSWORD>
SPRING_DATA_REDIS_URL=${{Redis.REDIS_URL}}
JWT_SECRET=<GENERATE_WITH_OPENSSL_RAND_HEX_32>
PAYMENT_WEBHOOK_SECRET=<ORGANIZER_TEST_SECRET>
GEMINI_API_KEY=<GOOGLE_AI_STUDIO_KEY>
GEMINI_MODEL=gemini-3.1-flash-lite
EVAL_ENABLED=true
EVAL_MAX_RIDERS=500
EVAL_MAX_RESTAURANTS=200
EVAL_MAX_CUSTOMERS=1000
DISPATCH_RADIUS_METERS=5000
RAILWAY_DEPLOYMENT_DRAINING_SECONDS=30
```

Railway injects `PORT`. The prod profile listens on all IPv4 interfaces and skips the local .env import. Use [health check path](https://docs.railway.com/deployments/healthchecks) `/actuator/health` and generate an HTTPS domain for the backend. Allow time for a cold database and migrations. The [draining setting](https://docs.railway.com/variables/reference) gives Spring time to close SSE clients and finish requests on SIGTERM.

**Evaluation exposure.** Anyone can mint synthetic accounts while evaluation is enabled. The organizer's shared webhook key is for test payments only. Use isolated test data. Keep evaluation enabled for judging and disable it when the evaluation period ends.

## 3. Verify the deployment

Check the deploy logs for the prod profile, Flyway V1 through V5 on first startup, schema validation and Tomcat startup. On redeploy expect an up-to-date schema. In Neon, run `SELECT version, success FROM flyway_schema_history ORDER BY installed_rank;` and verify five successful rows. If TLS fails, verify the direct host and CA path before retrying. Keep certificate and hostname verification enabled.

```sh
BASE=https://<YOUR_RAILWAY_DOMAIN>
curl -i "$BASE/"
curl -fsSL -o /dev/null -w '%{http_code}\n' "$BASE/docs"
curl -fsS "$BASE/actuator/health"
curl -fsS "$BASE/v3/api-docs" | jq '.info.title'
curl -i -X POST "$BASE/api/orders"
```

Expect a redirect to /docs, 200 after Swagger redirects, only `{"status":"UP"}`, the title Tomato Live and a 401 for the unauthenticated order request. Open the page in a browser to check the HTTPS redirects and assets.

Repeat the [README walkthrough](../README.md) against this domain with newly created actors. Keep tokens private. Pay with a signed webhook and move the order to READY. Check that the nearby rider sees an offer, accepts it and can send location updates. Use the customer token to watch the order.

```sh
curl -N -H "Authorization: Bearer $CUSTOMER_TOKEN" "$BASE/api/orders/$ORDER_ID/track"
```

Check for an immediate snapshot, changes on payment and rider movement, and a refresh roughly every ten seconds while idle. Disconnect and run the command again for the latest snapshot. Clients must reopen the connection after a deploy. Earlier events are not replayed. Ask support about the order and check Gemini usage in the provider console because a fallback response alone cannot prove the provider was called.

## 4. Resource and reliability checks

- Build locally with `docker build -t tomato-live:latest .`. The wrapper caches dependencies in the build stage. Run `./mvnw test` separately with Docker available. The runtime contains the Java 21 JRE and executable JAR, runs as UID 10001 and needs no local files.
- With 512 MiB, the heap target ceiling is about 205 MiB. The rest covers native allocations including class metadata, threads and buffers. Monitor total memory and restarts during judging. Hikari allows five connections and releases idle ones. TLS verifies Neon's hostname and CA. All Redis operations use the same authenticated connection settings.
- A committed READY transition wakes the worker. While orders await assignment it checks every 750 ms after each run. Offer expiry is enforced in the database transaction. Startup recovers outstanding work. A 30-minute safety scan covers missed notifications. Keep one replica because the wake signal is local. Check outstanding READY orders during deployment handover.
- Review [Railway Free](https://docs.railway.com/pricing/free-plan) and [Neon limits](https://neon.com/docs/introduction/plans). Track usage for both backend and Redis, cold starts and database compute through 31 January 2027. Free quotas can interrupt service. A successful deploy health check does not guarantee ongoing availability.

## Local verification on 26 December 2026

The Maven compile and all 36 standard tests passed. The separate DispatchLoadIT delivered 300 orders with 100 riders in 36.519 seconds excluding startup. That run used the local test environment.

The production image ran locally with one CPU and 512 MiB, a temporary test CA, an empty PostgreSQL 17 database over TLS 1.3 and authenticated Redis 7.4. All five migrations succeeded. The application started in about 64 seconds while other tests were running. Docker reported 373.9 MiB near the end and the cgroup peak was 380.4 MiB. Graceful shutdown completed without an OOM kill.

The HTTP check covered the redirect, UI resources, minimal health, unauthorized order access, 410 evaluation actors, signed payment, worker offers, acceptance, rider movement, SSE refresh and reconnection, local support and delivery. Redis reported GEO, stream and publish operations and an active tracking subscriber. Allow repeated snapshots when checking ETA and keep test groups geographically separate so earlier riders cannot receive new test offers.

The 512 MiB run was a functional check. Repeat the load test against isolated staging before assuming the same throughput. Live Neon certificates, Railway private networking, proxy streaming, GitHub autodeploy and Gemini access still need hosted verification.

## Investigate a READY order without offers

Use the database and Redis service attached to the running backend. Replace the UUID placeholders. These checks are read-only. Run the first query twice, about ten seconds apart, in separate transactions.

```sql
SELECT clock_timestamp() AS observed_at, o.status, o.payment_status,
       o.rider_id, o.next_dispatch_at, s.longitude, s.latitude,
       (SELECT count(*) FROM rider_offers f WHERE f.order_id = o.id) AS all_offers
FROM orders o
JOIN restaurants s ON s.id = o.restaurant_id
WHERE o.id = '<ORDER_UUID>';

SELECT u.is_active, r.capacity, r.active_orders,
       (SELECT count(*) FROM rider_offers f
        WHERE f.rider_id = r.id AND f.status = 'PENDING'
          AND f.expires_at > clock_timestamp()) AS reserved_slots
FROM riders r
JOIN users u ON u.id = r.id
WHERE r.id = '<RIDER_UUID>';
```

- A moving deadline with zero offers means PostgreSQL is claiming work. Check Redis and the worker logs for publishing and dispatch failures. The deadline is advanced before publishing, so it cannot prove consumption.
- An overdue deadline that stays fixed calls for checking the running revision, scheduler errors, service sleep and database locks. A null deadline on an unassigned READY row was skipped by the old query. The updated worker treats it as immediately due.
- A future deadline can be the five-second retry or a pending offer's expiry. Each live pending offer also reserves one rider slot, including offers on other orders.
- The offers API lists only unexpired pending offers for that rider. An expired offer remains in PostgreSQL.

From an authenticated Redis console, use the restaurant longitude first and the configured radius in metres.

```text
GEOPOS tomato:riders:geo <RIDER_UUID>
TTL tomato:riders:heartbeat:<RIDER_UUID>
GEOSEARCH tomato:riders:geo FROMLONLAT <LONGITUDE> <LATITUDE> BYRADIUS 5000 m ASC WITHDIST
XLEN tomato:dispatch
```

A TTL of -2 means the heartbeat is absent. A location in GEO can outlive its heartbeat. The rider app must ping every five seconds. An empty stream is normal after consumption. A growing stream can indicate a stalled consumer. Look for dispatch attempt failures or scheduled task exceptions in Railway logs. Avoid editing the order, its deadline or Redis keys during diagnosis.

### Check an individual offer

Run this read-only query near the time of GET. Use the order ID and the rider UUID
from the request path. Compare the same offer ID across observations because
reassignment can create a new row for the same order.

```sql
WITH observed AS (SELECT clock_timestamp() AS at_time)
SELECT f.id AS offer_id, f.rider_id, f.status, f.created_at, f.expires_at,
       observed.at_time, f.expires_at - observed.at_time AS time_left,
       (f.rider_id = '<RIDER_UUID>' AND f.status = 'PENDING'
        AND f.expires_at > observed.at_time) AS visible_at_observation
FROM rider_offers f
CROSS JOIN observed
WHERE f.order_id = '<ORDER_UUID>'
ORDER BY f.created_at DESC;
```

Zero or negative time left excludes the offer even when status is still PENDING.
The database compares absolute instants. Changing the displayed time zone
does not extend the deadline. A later database query cannot prove what was
committed at the exact instant of a previous HTTP request.
