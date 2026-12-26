# AI usage log

## 21 December 2026 — Swagger UI and OpenAPI

- Nitin requested public documentation at `/docs` for implemented operations,
  a JWT bearer scheme, contract examples and integration tests.
- OpenAI Codex inspected the Spring Boot setup, controllers, DTOs, security and
  exception handling. It selected springdoc WebMVC UI 3.3.0, added annotations
  and health documentation, wrote tests and updated the project guides.
- The generated specification follows the evaluation controller's feature flag.
  JWT protection remains in Spring Security. The examples contain placeholders.
- Verification covers the HTTP redirect, UI assets, config, JSON schemas,
  bearer scheme, disabled evaluation mode and anonymous access restrictions.
  Browser interaction with the Authorize dialog was not tested.
- Clean compile and full Maven suite passed with 21 tests and no failures, errors or skips.

## 21 December 2026 — Walkthrough and README

- Codex expanded the README from the implementation, configuration and tests.
  It documented the UUID demo, design trade-offs, failure cases and proposed M2 work.
- Verified local links, JSON parsing and shell syntax. Maven compilation and
  all 21 tests passed. The live demo commands were not run against the local database.

## 24 December 2026 — Orders, rider pings and asynchronous dispatch

- Nitin approved the proposed order payload and state machine and requested M2,
  M3 and M4 together. Codex implemented V3/V4, JWT ownership checks, retry
  protection, order history, location updates, Redis Streams and timed offers.
- Key decisions include database-enforced customer/key uniqueness, ordered
  row locks, database-clock expiry and scheduled recovery of lost stream jobs.
  The application uses customer-supplied item prices for this hackathon.
- Replaced test-only order and offer routes with the production controllers.
  Fixed an ambiguous enum import and an old authentication test that used a
  non-UUID order ID. Clean compilation and all 31 default tests passed.
- Tests supply payment evidence in temporary PostgreSQL instances because M6
  remains pending. There is no payment bypass in production. The load test
  uses MockMvc and local containers, so it excludes external network costs.
- DispatchLoadIT delivered 300 orders with 100 moving riders in 13.386 seconds
  and 11.067 seconds in two runs. The second included the final heartbeat recheck.

## 24 December 2026 — Signed payments, live tracking and customer support

- Codex implemented the exact provider webhook, event ledger and replay guards,
  then SSE through Redis Pub/Sub and Gemini tool selection with local rendering.
- Design choices include a five-minute signature tolerance, HTTP 409 for
  repeated events, a ten-second tracking refresh, distance-based ETA and
  stage thresholds. The support payload uses order_id and question.
- Clean compilation and 35 regular tests passed. The end-to-end stream test
  uses an actual HTTP connection. Payment tests use generated secrets. Gemini
  routing uses a local HTTP stub. No live provider credentials were configured.
- DispatchLoadIT completed 300 signed-payment orders with 100 moving riders in
  17.592 seconds locally, excluding startup. All assignment and capacity assertions passed.

## 26 December 2026 — Railway deployment preparation

- Nitin requested a Java 21 Docker deployment, Neon TLS, private Redis, public
  Swagger redirect, minimal health and a 512 MiB runtime check.
- OpenAI Codex inspected the project, added the image and production profile,
  separated local imports, reduced idle dispatch polling, closed tracking
  streams on shutdown and updated tests and the deployment guide.
- The new health test detected extra probe group metadata. Disabling probe
  groups fixed it. Compilation, 36 tests and the separate 300-order test passed.
- Local production smoke checks used disposable TLS PostgreSQL and authenticated
  Redis. The first checks encountered a repeated SSE snapshot and a rider
  selection mismatch in a reused area. Waiting for an updated snapshot and
  isolating the area yielded a complete delivery. Peak memory was 380.4 MiB.
  Hosted services and live Gemini remain unverified. See docs/DEPLOYMENT.md.

## 26 December 2026 — Dispatch retry investigation

- Nitin reported a paid READY order without offers. Codex traced the status
  transaction, worker, Redis GEO and heartbeat keys, stream and offer locks.
- The original worker passed an offline-to-online test on the prod profile
  after the test setup supplied the disposable Redis URL. A separate test
  reproduced an unassigned READY row skipped indefinitely with a null deadline.
- Updated only the due-row filter and ordering in the worker. Added regression
  tests and read-only deployment diagnostics. Compile and 38 tests passed.
  Production state was unavailable, so the incident cause remains open.

## 26 December 2026 — Rider offer visibility

- Nitin reported stored offers with an empty authenticated GET response.
  Codex traced JWT checks, controller binding, JDBC, offer creation and expiry.
- Added RiderOffersHttpTests with five real HTTP scenarios, including the
  complete deadline, separate transaction visibility, co-located riders, full
  reservations, and application restart with a changed database session zone.
- The focused tests passed. A PENDING row after its deadline reproduced the
  empty response. The original production request timing remains unknown.
  Added a read-only diagnostic query and updated the walkthrough. No runtime
  or API changes were needed.

## 27 December 2026 — Submission preparation

- Nitin requested G1, G2, a mandatory requirements check and GitHub publication.
  Codex reviewed the state machine, worker, account and payment checks, support
  tools, tracking and deployment documentation. Added an expired rider versus
  replacement acceptance race plus a Python standard-library HTTP simulator.
- SimulatorIT gives the script disposable PostgreSQL and Redis, a temporary
  signing secret and a local HTTP server. It verifies paid deliveries, matching
  accepted offers and released rider capacity. Capturing the script output in
  a temporary file resolved a Maven test output warning on the first run.
- All 44 regular tests and both separate integration runs passed. The HTTP
  simulator completed 200 orders with 100 moving riders in 7.55 seconds after
  setup. DispatchLoadIT completed 300 in 8.101 seconds locally using MockMvc.
  Hosted checks were read-only. Gemini tool routing was tested with a stub.
