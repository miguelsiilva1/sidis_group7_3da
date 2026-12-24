# 11. Known limitations and possible improvements

**Author:** Diogo Nogueira (draft gathering the limits written in each part; to be reviewed by Miguel
Silva and Vasco Magolo). Each limit is one the group measured or wrote down in its part; the section
that shows it is named in brackets.

## 11.1 Consistency and the Sagas

- **T1 overlap check optimization (measured on k3s):** `ScheduleFlightUseCase` previously read
  `flightsAcrossReplicas.findAll()` and double-parsed every flight (~3700 rows, steady-state p50 0.14 s → 1.1 s,
  measured in the k3s cluster on 24 December). `ReadModelFlights.hasOverlappingFlight(...)` now filters in SQL
  by aircraft registration and parses raw JSON in one pass. On k3s (2026-12-24), Run 1 (0 → 1,471 flights)
  measured steady **p50 = 222 ms / p95 = 435 ms**, and Run 2 (1,471 → 2,509 flights) measured steady
  **p50 = 322 ms / p95 = 481 ms** (0 problems). *Further improvement:* add a dedicated aircraft/window index
  or delegate overlap strictly to T3 (3.3, ADR 0010), since a single busy aircraft still grows linearly.
- **The lock of T1 is per JVM.** Two overlapping Sagas sent to different flight-ops replicas can both pass
  T1; only T3 stops the second one, which is then compensated (3.3). The result is correct, but the
  second Saga does T2 and its compensation for nothing.
- **T3 has no circuit breaker.** While aircraft-maintenance cannot decide (F2), every Saga still sends
  T3, waits for its answer and sends it once more, so a client waits up to about 5 s for its 503 (6, 6.2).
  *Improvement:* a breaker on the T3 commands, like the one on airports-routes, would refuse new Sagas at
  once while it is open.
- **The events of T3 name the service, not the planner.** Finding who scheduled a flight takes the
  correlation id to flight-ops ([section 5](05-event-sourcing.md)).

## 11.2 Availability

- **One instance of Keycloak, of RabbitMQ and of each PostgreSQL on the laptop.** The brief allows it,
  but each is a single point of failure: without the event store there are no reservations, without the
  slot store no T2, without the Saga store no new Saga ([section 9](09-deployment-and-governance.md),
  ADR 0007). *Improvement:* three RabbitMQ brokers (already the layout on three machines) and a
  replicated PostgreSQL (one primary and standbys, with automatic failover).
- **A shared store down takes its service out of the entry.** Readiness follows the database of the
  instance, as WP2 asks, so in k3s the entry refuses even the reads of aircraft (503) while the event
  store is down, although each replica could answer them from its projection (7, ADR 0009 amendment).
  *Improvement:* a readiness for writes and another for reads, so that the entry only stops sending the
  requests the replicas cannot answer.
- **Reprocessing dead letters is by hand.** `deploy/dead-letters.py` shows and reprocesses them on
  request, and an alert on a dead-letter queue that is not empty is missing (6.1).

## 11.3 Data growth

- **An aircraft's snapshot holds every reservation it ever had.** After about 1800 reservations the
  snapshot of CS-TKA was 207 KB, written every 5 events and read by every T3 (measured in the event store
  of the k3s cluster). *Improvement:* keep in the state only the reservations that can still
  conflict with a new flight (those not yet ended), and the rest in the events only.
- **A replica's listings are up to half a second behind** a change made on another replica; reading
  the aircraft itself is always from its stream ([section 5](05-event-sourcing.md)).

## 11.4 Observability

- **Jaeger keeps its traces in memory (noise filtered — measured on k3s).** Idle services previously sent
  ~68 traces/s (20 `flight-ops`, 29 `aircraft-maintenance`, 19 `airports-routes`), filling the 20000-trace
  buffer in ~5 minutes. With `NoiseFilteringObservationConfig` in `common` (dropping `tasks.scheduled.*`,
  `spring.scheduling.*`, `/readyz`, `/actuator/**`, `GET /internal/replicas/**`, and their servlet-context
  security spans), idle traffic dropped to **29.0 traces/s** (v1) and **10.10 traces/s** (v2: 3.50
  `flight-ops`, 3.20 `aircraft-maintenance`, 3.40 `airports-routes`) — an **85% reduction** (~33 min
  retention). Remaining idle spans are early `security filterchain` observations emitted before
  `RequestContextHolder` is bound. *Further improvement:* persist traces to disk.

## 11.5 Security and deployment

- **Certificates are renewed by hand**, and **a token cannot be revoked** before its 15 minutes end
  ([section 8](08-security.md)).
- **During a Blue-Green switch**, a flight written in the last 3 s may not be found by its id for a
  moment ([section 9](09-deployment-and-governance.md)).
- **One computer with 8 GB for Docker cannot run the observability tools and a Blue-Green deployment
  together**: 240 of 2141 requests failed when it was tried
  ([section 9](09-deployment-and-governance.md)). The failure experiments were run without a
  Blue-Green deployment for this reason.
- **The compose environment has no health checks at its entry** (nginx), so a stopped replica still gets
  requests until its timeout; it is for development, and the experiments that measure availability were
  repeated in k3s, whose entry checks `/readyz` every second (6.2).
