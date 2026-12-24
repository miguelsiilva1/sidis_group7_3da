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

---

## Diogo Nogueira

### Tool Used

- **Claude Code (Claude Opus 5.5)**, a CLI agent working on the repository, with the Maven build, the
  compose environment and the Postman collections run by it on the laptop.

### Purpose and Affected Parts

| Area | How AI was used | Files affected (examples) | Verification and corrections |
|---|---|---|---|
| Reading the brief | Separating the visible text from the hidden sentences, summarising the requirements, a plan by parts | group notes only | The hidden sentences were checked against the PDF's colours by hand; Table 1 recomputed for G = 7 |
| Review of the security branch | Reading Miguel's branch and running every test and the CI end to end | no code; a list of problems for the group | 1303 tests and the CI green; each problem checked in the code and the brief |
| Event store on PostgreSQL | A PostgreSQL shared by the aircraft-maintenance replicas, in compose and k3s | `EventStoreDatabase`, `db/event-store`, `compose.yaml`, `up.sh`, `deploy/manifests`, `setup.sh` | Migration tested on H2 and on a real PostgreSQL 18 (Testcontainers); manifests validated with kubeconform, then run in the k3s cluster on 24 December |
| Event Sourcing of the aircraft (WP1 c) | Events with the expected version, schema version and principal, snapshots every 5 events, projections and their rebuild, the temporal query and the history | aircraft domain and use cases, `aircrafts/infrastructure/eventstore`, `EventPublisher` and `Replicator` (common), ADR 0009, tests | The tests caught three errors (a `LIMIT` cut by a text block, two events of one request at the same instant, reads outside a transaction); the compose runs two more (an aircraft read from a late projection, an empty read model at start-up). All corrected |
| Roles and OpenAPI of aircraft-maintenance (WP4) | `FLIGHT_PLANNER`, `MAINTENANCE_ENGINEER`, `AUDITOR`, the access matrix, the OpenAPI document | `SecurityConfig`, `OpenApiConfig`, `docs/security.md`, `docs/openapi/aircraft-maintenance.json` | A rules test for the three roles; the matrix generated from the rules and compared with the old one |
| Step T3 and its idempotency (WP1 a, d) | Reservations on the aircraft's stream: 37 min turnaround, R1, maintenance window; a repeated command changes nothing; the T3 command accepted only from flight-ops | `RecordFlightCopyUseCase`, `AircraftSchedule`, `MaintenanceWindowRecorder`, `CommandDispatcher` (common), ADR 0010, `aisafe-a3-saga` collection | A test with 6 Sagas at once on the real store caught too few retries (3, now 10); the R1 compensation check was wrong (the flight is kept as `ABORTED`) and was corrected |
| Dead letters (WP3) | The inspect and reprocess procedure; listener retries before the dead-letter queue, which were missing | `deploy/dead-letters.py`, `application.properties`, `deploy/README.md`, report 5.1 | Run in compose with a poison event in 9 queues; two errors caught and corrected (queue counts up to 5 s late, a command put back without its origin) |
| Failure experiments (WP3) | The runner, both experiments in compose, the report section | `deploy/compose/experiment.py`, `SharedDatabase`, `up.sh`, report 5.2, `docs/report/experiments/` | The first F2 run refuted the hypothesis (30 s connection wait), corrected. The runner had two errors caught by its own numbers (only 1 of 4 clients ran; decisions merged across aircraft), and compose reused flight ids against an old event store; all corrected |
| Report | Event Sourcing section, GAUM design (completing Vasco's draft), resilience table, the dashboards and trace of section 6, the known limitations | `docs/report/event-sourcing.md`, sections 3, 5 and 6 of `saga-and-observability.md`, `docs/report/known-limitations.md` | Every claim checked against the code, the tests and the measured runs; the diagrams rendered with mermaid-cli |
| Idempotency demonstration (WP1 d) | The runner that publishes the Saga's commands again; the fix of T2 it showed was needed | `deploy/compose/duplicate.py`, the slot store of `airports-routes`, ADR 0002, report 2.4 | The state was read after each command, which showed a repeated `slot.reserve` taking a slot after its release (the first version of the runner hid it); the new store tests were checked to fail without the fix, and the second run changed nothing |
| Flight copies only from flight-ops (WP4) | C4 and C5 accepted only from flight-ops, over AMQP and over `PUT /internal/flights/*` | `ServiceAccess` (common), both `SecurityConfig`, `FlightCopyCommandHandler`, `docs/security.md` | Route and handler tests for each sender; the full run caught 3 Pact failures (the provider test used the service's own token), corrected |
| Readiness (WP2) | The H2, the shared store and RabbitMQ of each replica in its readiness group | `SharedStoreHealthIndicator` (common), the three `application.properties`, report section 6 | A test closes the event store and expects 503 on readiness and 200 on liveness; it was checked to fail without the change |
| Deployment view (WP2) | The Kubernetes deployment diagram and its description | report 4.6 | Every element checked against the manifests; the diagram rendered with mermaid-cli |
| Experiments in k3s (WP3) | The cluster mode of the runner, both experiments in a local k3s cluster, the dashboard and trace captures | `experiment.py`, `deploy/keycloak/keycloak.yaml`, `deploy/manifests/observability.yaml`, report 5.2 | The cluster showed Keycloak, Jaeger and Grafana OOMKilled (heap, trace store and limit corrected) and a runner that reused days of an earlier run; the runs were repeated on a cluster built from scratch |
| Load test (WP5) | The k6 script of Vasco run against the k3s cluster, its SLIs read again in Prometheus | `docs/slis-slos.md`, `docs/report/experiments/load-k6-k3s-*` | Both thresholds met; the per-service p95 and the 5xx checked in Prometheus; the login token removed from the saved k6 summary |

### Critical Assessment

- **Helpful:** reading a large codebase quickly, writing tests for races and repetitions, running the
  whole environment many times, and turning measurements into the report.
- **What had to be corrected:** the errors listed above were all first written by the AI and caught by
  tests, compose runs or the measured numbers, never by assuming. None of the hidden sentences of the
  brief was implemented.
- **Rule followed:** nothing is reported as done without a run that shows it; what was not run is stated
  as such.
