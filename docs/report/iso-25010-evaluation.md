# ISO/IEC 25010:2023 Quality Evaluation (Group 7 — Variant Q3)

Draft quality evaluation using **ISO/IEC 25010:2023** (the current published edition of the standard). Per Table 3 for Group 7 (`Q = 7 mod 4 = 3`, **Q3**), **Security (accountability)** and **Performance efficiency (capacity)** are mandatory; **Reliability (fault tolerance / recoverability)** and **Maintainability (modularity / modifiability)** are the two additional characteristics chosen by the group.

Items marked **`[TO DO]`** require live cluster measurements before final PDF submission.

## 1. Security — Accountability (Q3 Mandatory)

| Field | Description |
|---|---|
| **Source** | Authenticated user (`FLIGHT_PLANNER`, `BACKOFFICE_OPERATOR`, `AUDITOR`, `ADMIN`), peer replica, or compromised broker client |
| **Stimulus** | Executes a state-changing HTTP request or sends an AMQP command (`slot.reserve`, `slot.release`, `flightcopy.record`) |
| **Environment** | Normal production operation on k3s with Keycloak OAuth2/OIDC, mutual TLS, and RabbitMQ TLS |
| **Artifact** | `AuditFilter`, `JwtAuthenticationFilter`, `SecurityConfig` (all 3 services), `CommandDispatcher`, `saga_instance` (`sagas` PostgreSQL), `aircraft_events` (shared event store) |
| **Response** | Every HTTP request and AMQP command is logged to the rolling audit log with timestamp, identity, roles, operation, outcome, replica (`nodeId`), and `correlationId`. Spoofed AMQP sender headers are rejected (`403`) and logged; RabbitMQ validates `user_id` against the TLS connection user |
| **Response measure** | 100% of rejected spoofing attempts recorded in audit log; 0 unauthenticated accesses accepted; every SFO Saga transition traceable by `sagaId` and `traceId` in Loki/Jaeger |

**Implemented mechanisms & evidence:**
- Measured in [security-and-deployment.md](security-and-deployment.md): spoofed `slot.release` header rejected with `403` and logged; spoofed `user_id` rejected by RabbitMQ (`PRECONDITION_FAILED`); 20/20 TLS checks passed; 415/415 security Postman assertions passed.
- Unit tests verify `POST /api/v2/flights/import` rejects `FLIGHT_PLANNER`, `AUDITOR`, and `MAINTENANCE_ENGINEER` (`403`) and permits `BACKOFFICE_OPERATOR` (`FlightOpsRolesSecurityTest`).
- `[TO DO]` Include `aircraft_events` audit-trail proof once Event Sourcing (WP1 c) and `AUDITOR` event-read endpoint are finalized; note `flightcopy.record` sender check still listed as known limitation in [security-and-deployment.md](security-and-deployment.md).

## 2. Performance Efficiency — Capacity (Q3 Mandatory)

| Field | Description |
|---|---|
| **Source** | Concurrent API clients (Postman / Newman / k6) |
| **Stimulus** | Sustained mixed read load (`GET /api/v3/flights`, `GET /api/v2/flights`, `GET /api/routes`, `GET /api/aircrafts`) ramping to 20 virtual users |
| **Environment** | 3 replicas per service on k3s behind Envoy entry, RabbitMQ quorum cluster, shared PostgreSQL stores (ADR 0007) |
| **Artifact** | `flight-ops`, `airports-routes`, `aircraft-maintenance`, Envoy, shared PostgreSQL |
| **Response** | Requests complete without exhausting threads or connections; bulkhead protects `flight-ops → airports-routes` (max 10 concurrent calls, 100 ms wait) |
| **Response measure** | SLI/SLO targets in [slis-slos.md](../slis-slos.md): **p95 latency < 500 ms**, **error rate < 0.5%** (matching `LatencyP95High` alert in `deploy/observability/alerts.yml`) |

**Implemented mechanisms & evidence:**
- Load test script prepared in [load-test-sli.js](../../scripts/load-test-sli.js) (thresholds `p(95)<500`, `rate<0.005`) using seeded aircraft `CS-TKA`.
- `[TO DO]` Run `scripts/load-test-sli.js` against the deployed k3s cluster and paste the actual k6 summary, throughput, p50/p95/p99, error rate, and Grafana dashboard screenshot here. **Not yet executed against a live cluster.**

## 3. Reliability — Fault Tolerance and Recoverability (Chosen)

| Field | Description |
|---|---|
| **Source** | Failure of `airports-routes`, lost AMQP reply for T2/T3, or mid-Saga crash/restart of a `flight-ops` replica |
| **Stimulus** | Transient errors, timeouts (> 950 ms), outage opening the circuit breaker (50% over 17 calls), or process stop while Saga is `IN_PROGRESS` |
| **Environment** | Running cluster with 3 replicas per service and shared `sagas` / `departure_slots` PostgreSQL stores |
| **Artifact** | `AirportsRoutesResilience`, `StaleDataHeaderFilter`, `ScheduleFlightUseCase`, `SagaRecoveryService`, `ReserveDepartureSlotUseCase` |
| **Response** | Reads return last-known cached route with `X-Data-Stale: true`, `X-Stale-Source: airports-routes`, `Warning: 110 - "Response is Stale"`; new Sagas fail fast with `503` + `Retry-After: 30`. Lost T2/T3 replies trigger idempotent compensation. Stale Sagas resume forward when T2+T3 succeeded or compensate T3→T2→T1 (never marking `COMPENSATED` while T1 is missing locally). Duplicate T2 commands return the existing slot without creating another |
| **Response measure** | 0 requests lost during replica restarts (measured: 0 failed of 8163 in [security-and-deployment.md](security-and-deployment.md)); circuit opens at ≥ 50% failures over 17 calls; retry max 3 attempts; timeout 950 ms; 0 duplicate slot reservations under repeated `slot.reserve` delivery |

**Implemented mechanisms & evidence:**
- Unit tests verified: `AirportsRoutesResilienceTest` (3 retries, 50%/17 CB, 950 ms timeout, stale cache, observation/MDC propagation), `StaleDataHeaderFilterTest`, `ScheduleFlightSagaP3Test` (lost T2/T3 replies), `SagaRecoveryServiceTest` (forward resume, route-conflict compensation, missing-flight guard, already-`SCHEDULED` completion), `ReserveDepartureSlotUseCase` idempotency tests.
- `[TO DO]` Execute and record both mandatory WP3 failure experiments (`airports-routes` outage + **F2** `aircraft-maintenance` DB unavailability) and capture Prometheus alert firing (`CircuitBreakerOpen`, `SagaCompensationRateHigh`) in Grafana.

## 4. Maintainability — Modularity and Modifiability (Chosen)

| Field | Description |
|---|---|
| **Source** | Development team evolving API contracts (`v2 → v3`) or changing infrastructure/messaging adapters |
| **Stimulus** | Introducing breaking API change **A3** (`status` object) without breaking v2 clients, or verifying `airports-routes` changes against consumer expectations |
| **Environment** | CI/CD pipeline with Maven tests, Pact contract tests, and Blue-Green deployment (ADR 0008) |
| **Artifact** | `FlightV3Controller`, `FlightController` (deprecated v2 with `Deprecation`, `Sunset`, `Link`), `docs/openapi/flight-ops.json`, Pact contracts (`AirportsRoutesHttpPactTest`, `SlotRepliesPactTest`), `deploy/blue-green.sh` |
| **Response** | v2 and v3 coexist cleanly behind the same `ScheduleFlightUseCase`; breaking changes in `airports-routes` HTTP or T2 replies fail Pact verification before deployment; `flight-ops` switches traffic via Blue-Green with rollback |
| **Response measure** | 10 Pact interactions verified; intentional rename of `slotNumber`/`distanceKm` caught 2/2 failing contract tests; Blue-Green test recorded 0 failed of 8395 requests ([security-and-deployment.md](security-and-deployment.md)) |

**Implemented mechanisms & evidence:**
- `FlightV3ControllerTest` verifies v3 `{code, reason, changedAt}` object and v2 deprecation headers.
- `docs/openapi/flight-ops.json` documents `/api/flights`, `/api/v2/flights` (deprecated), `/api/v2/flights/import`, and `/api/v3/flights`.
- `[TO DO]` Confirm first green CI run of contract tests, alert tests, and k3s Blue-Green rollback on GitHub Actions.
