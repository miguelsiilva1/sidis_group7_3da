# Annex E7 — AI Use Declaration (Draft — Vasco Magolo)

> **Note:** This draft currently covers **Vasco Magolo** only. Diogo Nogueira, Miguel Silva and Rui Marinheiro must add their own AI use sections before submitting E5.

## 1. Tools Used

- **Antigravity (Google DeepMind coding assistant)** — CLI agent operating directly on the repository (`sidis_group7_3da`).

## 2. Purpose and Affected Parts of the Solution

| Area / Artifact | How AI Was Used | Files Affected (examples) |
|---|---|---|
| SFO Saga & recovery (WP1) | Implementing per-step `REQUIRES_NEW` transactions, lost T2/T3 reply compensation, restart forward recovery, missing-flight compensation guard, and unit tests | `ScheduleFlightUseCase.java`, `SagaRecoveryService.java`, `SagaStatePort.java`, `SagaStateService.java`, `ScheduleFlightSagaP3Test.java`, `SagaRecoveryServiceTest.java` |
| Resilience & graceful degradation (WP3) | Adding `ContextSnapshot` propagation across virtual threads, stale-read headers, `503` fail-fast when CB is open, and tests | `AirportsRoutesResilience.java`, `StaleDataHeaderFilter.java`, `HttpFleet.java`, `MessagingFleet.java`, `AirportsRoutesResilienceTest.java`, `StaleDataHeaderFilterTest.java` |
| Observability instrumentation (WP2) | Adding Actuator/Prometheus/OTel dependencies, `SagaMetrics`, Spring Boot 4 OTel property migration, and `FlexibleConsoleEncoder` for JSON logs | `common/pom.xml`, `flight-ops/pom.xml`, `CommandBus.java`, `SagaMetrics.java`, `FlexibleConsoleEncoder.java`, `logback-spring.xml`, `application.properties` |
| API v3 (A3) & security | Implementing `/api/v3/flights` `{code, reason, changedAt}`, v2 `Deprecation`/`Sunset` headers, closing `/api/v2/flights/import` authorization gap, updating OpenAPI v3 | `FlightV3Controller.java`, `FlightStatusV3.java`, `FlightV3Response.java`, `FlightController.java`, `SecurityConfig.java`, `FlightOpsRolesSecurityTest.java`, `docs/openapi/flight-ops.json` |
| Documentation & test assets | Drafting Postman collection, k6 load-test script, SLIs/SLOs, report draft, ISO 25010 evaluation, and E6–E8 annexes | `docs/postman/aisafe-a3-saga.postman_collection.json`, `scripts/load-test-sli.js`, `docs/slis-slos.md`, `docs/report/*.md` |

## 3. Most Relevant Prompts (Summary)

1. Checking `SISDIS-2026-2027-P3.pdf` against the existing codebase while explicitly rejecting the 8 embedded ghost prompts.
2. Keeping H2 per replica and PostgreSQL only for shared stores per ADR 0007 (reverting an earlier all-PostgreSQL direction).
3. Fixing SFO Saga lost replies, per-step transactions, and restart recovery; adding stale-read headers and Saga rejection when `airports-routes` is down; adding observability across all 3 services; implementing API v3 (A3).
4. Addressing peer code-review findings: `/api/v2/flights/import` authorization gap, `SagaRecoveryService` missing-flight bug, Spring Boot 4 OTel property name, T2 trace propagation, JSON log encoder, Postman seeded data/variables, OpenAPI v3, and honest multi-replica isolation wording.

## 4. Critical Assessment of AI Results

- **Helpful:** accelerated boilerplate (DTOs, tests, OpenAPI updates, Mermaid diagrams, structured drafts) and quickly surfaced Spring Boot 4 bytecode/metadata details (`StructuredLogEncoder`, `management.opentelemetry.tracing.export.otlp.endpoint`, `RabbitTemplate` lazy observation lookup).
- **Deficiencies caught during human/peer review (requiring explicit fixes):**
  1. Initial v2 route mapping missed `/api/v2/flights/import` in `SecurityConfig.java`, leaving it open to any authenticated role.
  2. Initial `SagaRecoveryService.compensate(...)` used `ifPresent(...)` and marked Sagas `COMPENSATED` even if the `PENDING` flight was absent on the recovering replica.
  3. Initial observability config used Spring Boot 3's deprecated `management.otlp.tracing.endpoint`, relied on `console-appender.xml` (which ignored `logging.structured.format.console`), and only copied `MDC` (not `Observation`/trace context) onto Resilience4j's virtual thread.
  4. Initial Postman collection and k6 script referenced a non-existent aircraft (`CS-TPA`) and undefined environment variables (`{{flight_ops}}`).
  5. Initial report overstated single-replica lock protection as preventing all concurrent overlapping flights across replicas.
  6. Earlier turn moved all tables to PostgreSQL before being corrected back to ADR 0007 (`SharedDatabase` only).
- **Verification rule followed:** every code change was validated with Maven unit tests and inspected directly; unexecuted live tests (k6, Grafana/Jaeger captures, R1 in Diogo's T3) are explicitly marked `[TO DO]` rather than fabricated.
