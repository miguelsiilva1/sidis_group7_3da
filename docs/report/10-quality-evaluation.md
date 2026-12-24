# 10. Quality evaluation: ISO/IEC 25010:2023 (variant Q3)

**Author:** Vasco Magolo.

Quality evaluation using **ISO/IEC 25010:2023** (the current published edition of the standard). Per Table 3 for Group 7 (`Q = 7 mod 4 = 3`, **Q3**), **Security (accountability)** and **Performance efficiency (capacity)** are mandatory; **Reliability (fault tolerance / recoverability)** and **Maintainability (modularity / modifiability)** are the two additional characteristics chosen by the group.

## 10.1 Security — Accountability (Q3 Mandatory)

| Field | Description |
|---|---|
| **Source** | Authenticated user (`FLIGHT_PLANNER`, `BACKOFFICE_OPERATOR`, `AUDITOR`, `ADMIN`), peer replica, or compromised broker client |
| **Stimulus** | Executes a state-changing HTTP request or sends an AMQP command (`slot.reserve`, `slot.release`, `flightcopy.record`) |
| **Environment** | Normal production operation on k3s with Keycloak OAuth2/OIDC, mutual TLS, and RabbitMQ TLS |
| **Artifact** | `AuditFilter`, `JwtAuthenticationFilter`, `SecurityConfig` (all 3 services), `CommandDispatcher`, `saga_instance` (`sagas` PostgreSQL), `aircraft_events` (shared event store) |
| **Response** | Every HTTP request and AMQP command is logged to the rolling audit log with timestamp, identity, roles, operation, outcome, replica (`nodeId`), and `correlationId`. Spoofed AMQP sender headers are rejected (`403`) and logged; RabbitMQ validates `user_id` against the TLS connection user |
| **Response measure** | 100% of rejected spoofing attempts recorded in audit log; 0 unauthenticated accesses accepted; every SFO Saga transition traceable by `sagaId` and `traceId` in Loki/Jaeger |

**Implemented mechanisms & evidence:**
- Measured in [section 8](08-security.md): spoofed `slot.release` header rejected with `403` and logged; spoofed `user_id` rejected by RabbitMQ (`PRECONDITION_FAILED`); 20/20 TLS checks passed; 415/415 security Postman assertions passed.
- Event Sourcing audit trail active in `aircraft_events` with `AUDITOR` read-only history/state endpoints ([section 5](05-event-sourcing.md), `AircraftEventSourcingSecurityTest`).
- Sender restrictions enforced on `slot.reserve`/`slot.release`, `flightcopy.record` (`FlightCopyRouteSecurityTest` across `aircraft-maintenance` and `airports-routes`), and `/internal/replicas/**` (`ReplicaRouteSecurityTest`).
- `FlightOpsRolesSecurityTest` verifies `POST /api/v2/flights/import` rejects `FLIGHT_PLANNER`, `AUDITOR`, and `MAINTENANCE_ENGINEER` (`403`) and permits `BACKOFFICE_OPERATOR`.

## 10.2 Performance Efficiency — Capacity (Q3 Mandatory)

| Field | Description |
|---|---|
| **Source** | Concurrent API clients (Postman / Newman / k6 / `experiment.py`) |
| **Stimulus** | Sustained mixed read load (`GET /api/v3/flights`, `GET /api/v2/flights`, `GET /api/routes`, `GET /api/aircrafts`) ramping to 20 VUs, and 4 concurrent SFO Saga clients |
| **Environment** | 3 replicas per service on k3s behind Envoy entry, RabbitMQ, shared PostgreSQL stores (ADR 0007) |
| **Artifact** | `flight-ops`, `airports-routes`, `aircraft-maintenance`, Envoy, shared PostgreSQL |
| **Response** | Requests complete without exhausting threads or connections; bulkhead protects `flight-ops → airports-routes` (10 concurrent calls, 100 ms wait); T1 overlap check filters rows by aircraft in `ReadModelStore` without double-parsing unrelated flights |
| **Response measure** | SLI/SLO targets in [slis-slos.md](../slis-slos.md): **p95 latency < 500 ms**, **error rate < 0.5%** (matching `LatencyP95High` alert) |

**Implemented mechanisms & evidence:**
- **k6 mixed-read load test on k3s** ([slis-slos.md](../slis-slos.md), `load-k6-k3s-20261224T134212`): **9,869 requests** (**82 req/s**), **0.00% errors**, **p95 21.0 ms** (median 8.9 ms, max 137.5 ms), **14,803/14,803 checks passed**; Prometheus p95: 19.3 / 24.6 / 24.2 ms. Independently re-verified on the updated cluster (`grafana/k6`, 2026-12-24): **9,589 requests** (**79.7 req/s**), **0.00% errors**, **p95 24.91 ms**, **14,383/14,383 checks passed**.
- **SFO Saga write capacity on k3s** (`participant-k3s-20261224T125858`, 4 concurrent clients): **534 Sagas in 20 s (~26.7 Sagas/s)**, **100% `201 Created`**, p50 **134 ms**, p95 **262 ms** (< 500 ms SLO); `GET /api/aircrafts/CS-TKA` p95 **43 ms**.
- **Accumulated-flights re-measurement (`experiment.py participant --k3s`, 2026-12-24):** Run 1 (0 → 1,471 flights): steady p50 **222 ms**, p95 **435 ms** (1,471/1,471 `CONFIRMED`, 0 problems); Run 2 (1,471 → 2,509 flights): steady p50 **322 ms**, p95 **481 ms** (1,038/1,038 `CONFIRMED`, 0 problems).

## 10.3 Reliability — Fault Tolerance and Recoverability (Chosen)

| Field | Description |
|---|---|
| **Source** | Failure of `airports-routes`, replica crash mid-Saga, **F2** `aircraft-maintenance` DB outage, or duplicate AMQP delivery |
| **Stimulus** | Transient errors, timeouts (> 950 ms), outage opening CB (50% over 17 calls), `kubectl delete pod aircraft-maintenance-1`, `statefulset/postgres-aircraft-maintenance --replicas=0`, or re-published T2/T3 command |
| **Environment** | 3 replicas per service on k3s with shared PostgreSQL stores (`sagas`, `departure_slots`, `aircraft_events`) |
| **Artifact** | `AirportsRoutesResilience`, `StaleDataHeaderFilter`, `ScheduleFlightUseCase`, `SagaRecoveryService`, `ReserveDepartureSlotUseCase`, `RecordFlightCopyUseCase`, `SharedDatabase` (1 s timeout) |
| **Response** | Reads fall back to cached route with stale headers; new Sagas fail fast with `503` + `Retry-After: 30`. Lost T2/T3 replies compensate idempotently; failed T2/T3 compensations leave Saga `COMPENSATING` for retry. Replicas without T1 skip recovery. Duplicate T2/T3 commands produce no state change |
| **Response measure** | 0 lost requests during replica restarts (0/8163 failed in [section 9](09-deployment-and-governance.md)); circuit opens at ≥ 50% over 17 calls; retry max 3; timeout 950 ms; 0 invariant violations across both k3s experiments; 0 duplicate reservations |

**Implemented mechanisms & evidence:**
- **Experiment 1 on k3s** (`participant-k3s-20261224T125858`): `aircraft-maintenance-1` force-deleted mid-run; **1934/1934 Sagas `201 CONFIRMED`**, p95 **262 ms** (steady) / **279 ms** (fault) / **371 ms** (recovery), **1934 `AircraftReserved`**, **0 duplicates**, reads 100% `200`.
- **Experiment 2 (F2) on k3s** (`database-k3s-20261224T130116`): `postgres-aircraft-maintenance` scaled to `0` for 30 s; **35/35** fault-phase Sagas refused **`503`** (p50 **3.9 s**, p95 **4.9 s**); after recovery **593 `CONFIRMED`/593 `AircraftReserved`** and **39 `ABORTED`/39 `AircraftReleased`**. Both `LatencyP95High` and `SagaCompensationRateHigh` alerts fired; complete 13-span trace `16ee8065ebe60b9c73b7fe1ba10758b7` captured in Jaeger ([section 7](07-observability.md)).
- **Duplicate message demos:** the first run (`duplicate-20261224T103608`) showed a repeated `slot.reserve` taking a slot again after its release; with that corrected, the second (`duplicate-20261224T104448`) changed nothing ([section 3.4](03-sfo-saga.md)).
- **Unit tests:** `AirportsRoutesResilienceTest`, `StaleDataHeaderFilterTest`, `ScheduleFlightSagaP3Test`, `SagaRecoveryServiceTest`, `ScheduledFlightJpaRepositoryAdditionalTest`, `ViewScheduledFlightsByAircraftUseCaseTest`, `DepartureSlotUseCasesTest`, `RecordFlightCopyUseCaseTest`.

## 10.4 Maintainability — Modularity and Modifiability (Chosen)

| Field | Description |
|---|---|
| **Source** | Development team evolving API contracts (`v2 → v3`) or changing infrastructure/messaging adapters |
| **Stimulus** | Introducing breaking API change **A3** (`status` object) without breaking v2 clients, or verifying `airports-routes` changes against consumer expectations |
| **Environment** | CI/CD pipeline with Maven tests, Pact contract tests, and Blue-Green deployment (ADR 0008) |
| **Artifact** | `FlightV3Controller`, `FlightController`, `V2DeprecationHeaderFilter` (RFC 9745 `Deprecation`, `Sunset`, `Link` on all v2 responses incl. `/import` and errors), `docs/openapi/flight-ops.json`, Pact contracts, `deploy/blue-green.sh` |
| **Response** | v2 and v3 coexist cleanly behind the same use cases; breaking changes in `airports-routes` HTTP or T2 replies fail Pact verification before deployment; `flight-ops` switches traffic via Blue-Green with rollback |
| **Response measure** | 10 Pact interactions verified; intentional rename of `slotNumber`/`distanceKm` caught 2/2 failing contract tests; Blue-Green test recorded 0/8395 failed requests ([section 9](09-deployment-and-governance.md)); full GitHub Actions pipeline green |

**Implemented mechanisms & evidence:**
- GitHub Actions pipeline confirmed green on the repository (`51f3301`, 24 December 2026), covering unit tests, Compose/TLS/Newman, Docker image publishing, Pact contracts, alert tests, and k3s Blue-Green rollback.
- `FlightV3ControllerTest` verifies v3 `{code, reason, changedAt}` object (persisted `statusChangedAt`, Saga `lastError`) and RFC 9745 `Deprecation: @1797984000`, `Sunset`, `Link` headers on `GET`/`POST`, `/import` (`201` and `403`), and `400` errors.
- `docs/openapi/flight-ops.json` documents `/api/flights`, `/api/v2/flights` (deprecated), `/api/v2/flights/import`, and `/api/v3/flights`.
