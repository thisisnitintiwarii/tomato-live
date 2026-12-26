# Tomato Live architecture

Tomato Live runs as a single Java 21 application. The HTTP handlers and dispatch
worker share a PostgreSQL transaction model. Redis serves short-lived location
data and carries notifications. See the [component diagram](README.md#architecture)
and [deployment guide](docs/DEPLOYMENT.md).

## What owns each decision?

| Decision | Source of truth | Enforcement |
| --- | --- | --- |
| Who can act? | Signed JWT and current user record | Spring Security checks the active account and role. Rider paths require the subject UUID. Order services check ownership. |
| Is this checkout a retry? | Customer, idempotency key and request fingerprint | PostgreSQL uniqueness and insert-on-conflict serialize retries. Changed payloads conflict. |
| Can a restaurant accept? | Order payment status | A verified event updates payment under an order lock. Acceptance requires payment. |
| Who is nearby? | Redis GEO and 60-second heartbeat | Search in distance order, then remove stale members. Longitude comes first. |
| Which rider owns an order? | PostgreSQL order, offer and rider rows | Row locks, a unique live offer per order and bounded active order counts. |
| What does a customer see? | Order history, payment, assigned rider and fresh position | One authorized lookup supplies SSE and customer support. |

## From checkout to delivery

1. The customer sends an idempotency key and items. The server computes the total
   from submitted unit prices. This demo trusts those prices. A commercial checkout
   would need an authoritative menu.
2. Payment verification signs the timestamp, dot and original request bytes.
   A five-minute timestamp window, unique event and order checks prevent replay.
3. The restaurant accepts a paid order and later marks it READY. Customers can
   cancel while PLACED. Restaurants can cancel PLACED or ACCEPTED orders. Admins
   can cancel ACCEPTED orders. READY closes cancellation.
4. READY stores the due time. After commit an event wakes the worker. It claims
   due rows with SKIP LOCKED and advances the retry time before sending IDs to
   Redis Streams. A lost publish is retried from PostgreSQL. Duplicate messages
   are safe because dispatch locks the order and checks for existing work.
5. Dispatch picks the nearest eligible untried rider in range, rotating previous
   candidates when necessary. A live offer reserves one slot. Each offer lasts
   30 seconds. GET filters by owner, status and database time. At expiry, the
   worker retires the old offer and searches again.
6. Acceptance locks the order then rider, checks heartbeat and capacity and uses
   a conditional update against the current database clock. A request waiting
   on a lock can expire while waiting. Only a successful claim increments the
   active count. Assignment leaves the order READY until rider pickup. Delivery
   releases the slot in the same transaction.

## Tracking, support and failure handling

- Rider pings refresh Redis GEO and heartbeat every five seconds. A missing
  heartbeat excludes a stale member. Empty searches retry after five seconds
  plus scheduling delay. The worker scans on startup and periodically for missed
  events. Use one replica because the immediate wake signal is process-local.
- Redis Pub/Sub signals a refresh after committed changes and location updates.
  SSE sends a new snapshot on connection and roughly every ten seconds as a
  fallback. Reconnecting reads current state. This stream has no replay log.
- ETA combines remaining preparation, pickup and travel using Haversine distance,
  a 25% road allowance and 20 km/h. After pickup only the customer leg remains.
  An unavailable assigned rider location makes the active ETA unknown.
- Gemini chooses a status or delay tool. The server selects the customer's order
  and builds the answer using verified values. A local selector handles provider
  failures. Delay labels describe observed stages and elapsed time.
- PostgreSQL and Redis do not share a transaction. Evaluation cleanup after a
  rollback is best effort. Dispatch checks rider existence and eligibility again
  in PostgreSQL. See [diagnostics](docs/DEPLOYMENT.md#investigate-a-ready-order-without-offers).

## Reproduce the checks

Run [the test suite](README.md#verification) with Docker available. The
[simulator](README.md#simulator) uses public HTTP routes. The separate
DispatchLoadIT exercises 300 orders through MockMvc. Timings from these two
workloads measure different paths.
