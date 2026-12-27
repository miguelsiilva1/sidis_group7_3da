# Annex E6 — Individual Contribution Statement

Group **7** (`G = 7`). Student numbers from [TeamMembersAndTasks.md](../TeamMembersAndTasks.md). Commit counts below reflect `git log --format="%an <%ae>" | sort | uniq -c` on `sidis/a3-flight-ops-p3` (based on `sidis/a3-integration`) on 27 December 2026; some authors appear under two Git display names or emails. Note that commit counts reflect commit habits rather than effort or scope.

> **Pending sign-off:** the split `33% / 34% / 33% / 0%` (Vasco / Diogo / Miguel / Rui) is agreed; the signature of Diogo Nogueira is still missing.

| Student Number | Name | Primary Ownership (A1–A3) | Work Packages / Artifacts | Commits in Git History | Contribution % | Signature / Date |
|---|---|---|---|---|---|---|
| **1231562** | Vasco Magolo | `flight-ops`, SFO Saga orchestrator, WP3 resilience, WP2 service instrumentation, API v3 (A3) | `ScheduleFlightUseCase` (per-step tx, lost-reply compensation, isolation limits), `SagaRecoveryService`, `SagaMetrics`, `AirportsRoutesResilience` (G=7, Observation/MDC propagation), `StaleDataHeaderFilter`, `NoiseFilteringObservationConfig`, `ReadModelFlights.hasOverlappingFlight`, `FlightV3Controller`, `V2DeprecationHeaderFilter`, `FlexibleConsoleEncoder`, `docs/openapi/flight-ops.json`, `aisafe-a3-saga` Postman, `docs/slis-slos.md`, `scripts/load-test-sli.js`, independent k6/Jaeger/T1 k3s re-measurements, report sections 1, 2, 3, 6, 7 and 10 | 201 (`vascomagolo@gmail.com` 158 + GitHub noreply 43) | 33% | Vasco Magolo / 27-12-2026 |
| **1241692** | Diogo Nogueira | `aircraft-maintenance` (aircraft/models), `common`, WP1 Event Sourcing, T3 and idempotency, WP3 dead letters and failure experiments | Event Sourcing of the aircraft (shared PostgreSQL event store, snapshots, projections, temporal query, ADR 0009), T3 on the aircraft's stream (37 min, R1, maintenance window, ADR 0010), roles and OpenAPI of `aircraft-maintenance`, `deploy/dead-letters.py`, `deploy/compose/experiment.py`, `deploy/compose/duplicate.py`, T2 idempotency fix, readiness probe, k6/k3s experiment runs, `common` messaging/outbox/read-models (A1–A2), report sections 5 and 11, 2.6, 3.4, 4 and the table of 6 (with Vasco), 6.1, 6.2, 7.2 | 177 (`Diogo Nogueira` 115 + `isneru` 62, same email) | 34% | `[TO SIGN]` |
| **1241131** | Miguel Silva | `airports-routes`, WP4 Security, WP5 Deployment/CI/CD/Contracts/Blue-Green, WP2 k3s stack | Keycloak OAuth2/OIDC, mTLS PKI, RabbitMQ `user_id` check, `departure_slots` store & T2 handlers, ADRs 0001–0008, Pact contracts (D1), Blue-Green (D1), Prometheus/Grafana/Loki/Jaeger k3s stack & alerts, report assembly, report sections 8 and 9 | 106 (`miguelsiilva1` 81 + `Miguel Silva` 25) | 33% | Miguel Silva / 27-12-2026 |
| **1241034** | Rui Marinheiro | HPA and gRPC (requirements for groups of 4) | Autoscaling of the `airports-routes` query replicas (ADR 0012) and the C2 route queries over gRPC (ADR 0011); CI run of the branch, report section 9.7 | 26 (`marinheiro` 23 + `Marinheiro19` 3, same email, on `sidis/a3-hpa-grpc`) | 0% `[TO AGREE]` | `[TO SIGN]` |

## WP Responsible Student Table (Statement Requirement)

| Work Package | Responsible Student |
|---|---|
| WP1 — Distributed Transactions (SFO Saga, Event Sourcing, Idempotency) | Vasco Magolo (Saga orchestrator & recovery) / Diogo Nogueira (Event Sourcing, T3, idempotency of T3 & T2 fix, GAUM design with Vasco) / Miguel Silva (T2 `departure_slots`) |
| WP2 — Observability (Prometheus, Grafana, Loki, Jaeger, Alerts, Instrumentation) | Miguel Silva (k3s stack & alerts) / Vasco Magolo (3-service instrumentation, JSON logs, tracing propagation, trace noise filter) |
| WP3 — Resilience & Failure Experiments | Vasco Magolo (`AirportsRoutesResilience`, `StaleDataHeaderFilter`, k6 script, k3s re-measurements) / Diogo Nogueira (resilience table of the other interactions, dead letters, failure experiments, k6 execution) |
| WP4 — Security & Accountability (Q3) | Miguel Silva (Keycloak, mTLS, PKI, RabbitMQ auth) / Vasco Magolo (`flight-ops` v2/v3 route rules) |
| WP5 — Deployment, CI/CD, Pact Contracts, Blue-Green, API v3 | Miguel Silva (CI/CD, k3s, Pact, Blue-Green) / Vasco Magolo (API v3 / A3, deprecation plan & filter, OpenAPI v3) / Rui Marinheiro (gRPC for C2, HPA of `airports-routes`, with AI assistance) |
| Report Assembly, ISO 25010 & E6–E8 | All active group members (Vasco Magolo, Diogo Nogueira, Miguel Silva) |
