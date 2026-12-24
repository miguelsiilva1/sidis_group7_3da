# Annex E6 — Individual Contribution Statement (Draft)

Group **7** (`G = 7`). Student numbers from [TeamMembersAndTasks.md](../TeamMembersAndTasks.md). Commit counts below reflect `git log --format="%an" | sort | uniq -c` on `sidis/a3-flight-ops-p3` (note: some authors appear under two Git display names).

> **Action required before submission:** each team member must review, adjust the exact WP percentages/responsibilities to match reality, and sign with name and student number.

| Student Number | Name | Primary Ownership (A1–A3) | Work Packages / Artifacts (Draft) | Commits in Git History | Estimated % `[TO CONFIRM]` | Signature / Date |
|---|---|---|---|---|---|---|
| **1231562** | Vasco Magolo | `flight-ops`, SFO Saga orchestrator, WP3 resilience, WP2 service instrumentation, API v3 (A3) | `ScheduleFlightUseCase` (per-step tx, lost-reply compensation, isolation limits), `SagaRecoveryService`, `SagaMetrics`, `AirportsRoutesResilience` (G=7, Observation/MDC propagation), `StaleDataHeaderFilter`, `FlightV3Controller`, `FlexibleConsoleEncoder`, `docs/openapi/flight-ops.json`, `aisafe-a3-saga` Postman, `docs/slis-slos.md`, `scripts/load-test-sli.js`, `docs/report/saga-and-observability.md` | 181 | `[TO CONFIRM]` | `[TO SIGN]` |
| **1241692** | Diogo Nogueira | `aircraft-maintenance` (aircraft/models), `common`, WP1 Event Sourcing, T3 and idempotency, WP3 dead letters and failure experiments | Event Sourcing of the aircraft (shared PostgreSQL event store, snapshots, projections, temporal query, ADR 0009), T3 on the aircraft's stream (37 min, R1, maintenance window, ADR 0010), roles and OpenAPI of `aircraft-maintenance`, `deploy/dead-letters.py`, `deploy/compose/experiment.py`, `common` messaging/outbox/read-models (A1-A2). Report: `event-sourcing.md`, GAUM (with Vasco), resilience table (with Vasco), 5.1, 5.2 | 74 | `[TO CONFIRM]` | `[TO SIGN]` |
| **1241131** | Miguel Silva | `airports-routes`, WP4 Security, WP5 Deployment/CI/CD/Contracts/Blue-Green, WP2 k3s stack | Keycloak OAuth2/OIDC, mTLS PKI, RabbitMQ `user_id` check, `departure_slots` store & T2 handlers, ADRs 0001–0008, Pact contracts (D1), Blue-Green (D1), Prometheus/Grafana/Loki/Jaeger k3s stack & alerts, `docs/report/security-and-deployment.md` | 82 (`miguelsiilva1` 57 + `Miguel Silva` 25) | `[TO CONFIRM]` | `[TO SIGN]` |
| **1241034** | Rui Marinheiro | `aircraft-maintenance` (maintenance) | Assignment 1–2 maintenance records/templates/parts; **`[TO CONFIRM WITH GROUP — nothing confirmed in Assignment 3 yet]`** | 62 (`isneru`) | `[TO CONFIRM]` | `[TO SIGN]` |

*Note: `pedroguilherme-web` / `Pedro Guilherme` (42 commits) appears in earlier template/history commits outside the 4-student roster in [TeamMembersAndTasks.md](../TeamMembersAndTasks.md); confirm whether to note as baseline/legacy history.*

## WP Responsible Student Table (Statement Requirement)

| Work Package | Responsible Student `[TO CONFIRM BY GROUP]` |
|---|---|
| WP1 — Distributed Transactions (SFO Saga, Event Sourcing, Idempotency) | Vasco Magolo (Saga orchestrator & recovery) / Diogo Nogueira (Event Sourcing, T3, idempotency of T3, GAUM design with Vasco) / Miguel Silva (T2 `departure_slots`) |
| WP2 — Observability (Prometheus, Grafana, Loki, Jaeger, Alerts, Instrumentation) | Miguel Silva (k3s stack & alerts) / Vasco Magolo (3-service instrumentation, JSON logs, tracing propagation) |
| WP3 — Resilience & Failure Experiments | Vasco Magolo (`AirportsRoutesResilience`, `StaleDataHeaderFilter`, k6 script) / Diogo Nogueira (resilience table of the other interactions, dead letters, failure experiments) |
| WP4 — Security & Accountability (Q3) | Miguel Silva (Keycloak, mTLS, PKI, RabbitMQ auth) / Vasco Magolo (`flight-ops` v2/v3 route rules) |
| WP5 — Deployment, CI/CD, Pact Contracts, Blue-Green, API v3 | Miguel Silva (CI/CD, k3s, Pact, Blue-Green) / Vasco Magolo (API v3 / A3, deprecation plan, OpenAPI v3) |
| Report Assembly, ISO 25010 & E6–E8 | All group members (`[TO CONFIRM]`) |
