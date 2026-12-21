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
