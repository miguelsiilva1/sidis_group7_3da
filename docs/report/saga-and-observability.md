# SFO Saga, Architecture Diagrams, Resilience and Observability (Group 7)

## 1. Group 7 Parameters and Variants (`G = 7`)

| Parameter | Formula | Calculation | Value |
|---|---|---|---|
| Minimum turnaround (WP1 a, T3) | `(30 + G) min` | `30 + 7` | **37 min** |
| Snapshot interval (WP1 c) | `5 + (G mod 7)` | `5 + 0` | **5 events** |
| Retry max attempts (WP3) | `2 + (G mod 3)` | `2 + 1` | **3 attempts** |
| Circuit Breaker failure rate threshold (WP3) | `40 + 5 × (G mod 5) %` | `40 + 5 × 2` | **50%** |
| Circuit Breaker sliding window size (WP3) | `10 + G calls` | `10 + 7` | **17 calls** |
| Timeout (WP3) | `800 + 50 × (G mod 4) ms` | `800 + 50 × 3` | **950 ms** |

| Dimension | Calculation | Variant | Requirement |
|---|---|---|---|
| R (SFO business rule) | `7 mod 3 = 1` | **R1** | Max 4 flight operations per aircraft on the same UTC calendar day (rejected in T3) |
| A (API v3 breaking change) | `7 mod 4 = 3` | **A3** | `status` string replaced by `{ "code", "reason", "changedAt" }` with renamed codes |
| F (2nd failure experiment) | `7 mod 5 = 2` | **F2** | Unavailability of `aircraft-maintenance` database during SFO Sagas |
| D (Deployment & contracts) | `7 mod 2 = 1` | **D1** | Blue-Green deployment of `flight-ops`; Pact contract for `airports-routes` T2 replies |
| Q (Mandatory quality attrs) | `7 mod 4 = 3` | **Q3** | Security (accountability) and Performance efficiency (capacity) + 2 chosen |

## 2. Orchestrated SFO Saga (`ScheduleFlightUseCase`)

### 2.1 Steps and Transaction Classification

| Step | Service | Type | Action | Compensation |
|---|---|---|---|---|
| **T1** | `flight-ops` | Compensable | Save `ScheduledFlight` in `PENDING` (own transaction, visible immediately) + record `saga_instance` in shared PostgreSQL (`sagas`) | Mark flight `CANCELED` (own transaction) |
| **T2** | `airports-routes` | Compensable | Verify route active, both airports certified for aircraft model, reserve departure slot (`slot.reserve` via AMQP) | Release slot (`slot.release`, idempotent) |
| **T3** | `aircraft-maintenance` | Compensable | Reserve aircraft instance (`flightcopy.record` via AMQP) on the shared `aircraft_events` stream, enforcing 37 min turnaround, maintenance windows and **R1** max 4/day UTC ([ADR 0010](../adr/0010-aircraft-reservation-t3.md)) | Send `CANCELED` copy (version + 1, idempotent) |
| **C5** | `airports-routes` | Compensable | Record flight copy for read model / popularity (A2 compatibility) | No extra state to undo (only T3/T2/T1 are compensated) |
| **T4** | `flight-ops` | Retriable | Mark `ScheduledFlight` as `SCHEDULED` (own transaction) + mark `saga_instance` `COMPLETED` | — |

**Order justification:** T1 creates the semantic lock (`PENDING`) first so concurrent requests immediately see an in-flight operation for the same aircraft. T2 runs before T3 because route/airport certification and hourly slot capacity are cheaper local checks in `airports-routes` and avoid reserving a scarce aircraft when no departure slot exists. T4 executes last as a local retriable update once all external reservations succeed.

### 2.2 Per-Step Transactions, Lost Replies and Restart Recovery

- `ScheduleFlightUseCase.execute(...)` uses `@Transactional(propagation = Propagation.NOT_SUPPORTED)` so no outer database transaction spans AMQP calls. Each local step (T1 `PENDING`, T4 `SCHEDULED`, T1 compensation `CANCELED`) commits in its own `REQUIRES_NEW` transaction, making `PENDING` immediately visible to other queries and preventing silent rollbacks.
- **Lost T2/T3 replies:** before sending T2 or T3 over RabbitMQ, the orchestrator persists intent (`markSlotPending` / `markAircraftPending`) in the shared `saga_instance` table (`sagas` PostgreSQL, [ADR 0007](../adr/0007-shared-stores.md)). If the reply times out (`FleetUnavailableException`), the orchestrator compensates idempotently (`releaseSlot` for T2; `CANCELED` copy + `releaseSlot` for T3).
- **Restart recovery (`SagaRecoveryService`):** every replica periodically claims stale `IN_PROGRESS` / `COMPENSATING` Sagas using optimistic locking (`version` column). If T2 and T3 already succeeded (`IN_PROGRESS` at `T3_AIRCRAFT_RESERVED` with `PENDING` flight), it **resumes forward** (C5 + T4); otherwise it **compensates in reverse order** (T3 → T2 → T1), persisting progress after each step.

### 2.3 Isolation Countermeasures and Known Limits

Because Sagas do **not** provide ACID isolation across distributed services, three countermeasures are implemented:

1. **Semantic lock (`PENDING` state):** T1 commits the flight immediately as `PENDING` (non-canceled), so overlapping requests on the same replica (or already replicated) see the reservation in progress.
2. **Per-aircraft guard + active Saga overlap check:** T1 checks both `flightsAcrossReplicas` and active `saga_instance` rows (`IN_PROGRESS` / `COMPENSATING`) inside a JVM-local per-aircraft lock (`synchronized`) before committing `PENDING`.
3. **Database uniqueness & optimistic concurrency:** `uk_flight_aircraft_departure` in `flight-ops` (prevents two flights with the exact same aircraft and start timestamp on the same database), `UNIQUE(airport_code, slot_hour, slot_number)` in `airports-routes` (`departure_slots`), and `version` optimistic locking on `saga_instance`.

**Multi-replica isolation guarantee (T3 + `flight-ops` save guard):** in `flight-ops`, the `synchronized` lock in `ScheduleFlightUseCase` is per JVM and `uk_flight_aircraft_departure` only prevents identical start timestamps on one H2 database, so two overlapping requests hitting different replicas can both pass T1 (and `ScheduledFlightJpaRepository.save` now refuses to overwrite an active flight when inserting a new one or applying another canceled flight). The **authoritative cross-replica guarantee** lives in **T3** (`aircraft-maintenance`, [ADR 0010](../adr/0010-aircraft-reservation-t3.md)): reservations are appended to the shared `aircraft_events` PostgreSQL stream with **expected-version optimistic concurrency** (re-reading and re-checking up to 10 times on conflict), enforcing the 37 min turnaround, maintenance windows and **R1** (max 4 departures per UTC day) so two overlapping Sagas on any replicas never both reserve the aircraft.

Unit test proof (single-replica concurrency): `ScheduleFlightSagaP3Test.twoConcurrentOverlappingSagasNeverBothSucceed` runs two concurrent overlapping requests against the **same** `ScheduleFlightUseCase` instance and verifies one succeeds and the other is rejected (`409`). Cross-replica overlap rejection is verified by T3 in `RecordFlightCopyUseCaseTest` and `JdbcAircraftEventStoreContract`.

### 2.4 Idempotency Under Duplicate Delivery (WP1 d)

- **T2 (`slot.reserve` / `slot.release`):** `ReserveDepartureSlotUseCase` looks up `flightOperationId` before allocating a slot; a duplicate `slot.reserve` returns the already-held slot without consuming another (`DepartureSlotUseCasesTest.ensureRepeatedRequestAnswersWithTheSameSlot`). `ReleaseDepartureSlotUseCase` returns `RELEASED` even when the slot is already freed (`ensureReleaseOfASlotNotHeldStillAnswersReleased`).
- **T3 & C5 (`flightcopy.record`):** carries the flight's `version` so older/duplicate copies do not overwrite newer state (compensations send `version + 1`).
- `[TO DO]` Capture a live RabbitMQ duplicate-delivery demonstration screenshot/log on k3s (publish the same `slot.reserve` twice and show `departure_slots` count stays 1).

## 3. Choreographed Saga Design — GAUM (Design Only, Not Implemented)

When an unscheduled maintenance record is created for an aircraft instance (*Ground Aircraft for Unscheduled Maintenance*), the system coordinates without a central orchestrator:

| Service | Consumes | Local Transaction | Publishes | Compensation |
|---|---|---|---|---|
| `aircraft-maintenance` | API request | Save unscheduled maintenance; append `AircraftGrounded` event (status → `GROUNDED`) | `AircraftGrounded` | Append `AircraftReturnedToService` if grounding fails validation |
| `flight-ops` | `AircraftGrounded` | Cancel every future flight assigned to that aircraft | `FlightOperationCancelled` (per flight) | Restore `SCHEDULED` if downstream refuses cancellation (rare) |
| `airports-routes` | `FlightOperationCancelled` | Release departure slot for the cancelled flight (`slot.release` logic) | `DepartureSlotReleased` | Idempotent — no duplicate release |

```mermaid
sequenceDiagram
    participant Eng as Maintenance Engineer
    participant AM as aircraft-maintenance
    participant MQ as RabbitMQ
    participant FO as flight-ops
    participant AR as airports-routes

    Eng->>AM: POST unscheduled maintenance
    AM->>AM: Record maintenance & append AircraftGrounded
    AM->>MQ: Publish AircraftGrounded
    MQ->>FO: Deliver AircraftGrounded
    loop Each future flight of aircraft
        FO->>FO: Cancel flight (CANCELED)
        FO->>MQ: Publish FlightOperationCancelled
        MQ->>AR: Deliver FlightOperationCancelled
        AR->>AR: Release departure slot
        AR->>MQ: Publish DepartureSlotReleased
    end
```

**Orchestration (SFO) vs Choreography (GAUM):**
- **SFO uses Orchestration** because the caller waits synchronously (`201` / `409` / `503`), the step order and compensations (T1–T4) are strict and conditional, and centralising state in `saga_instance` makes recovery and debugging straightforward.
- **GAUM uses Choreography** because grounding an aircraft is a broadcast domain fact with independent downstream reactions, no strict synchronous response is required from all consumers, and adding new listeners later requires no change to `aircraft-maintenance`.

## 4. Architecture Diagrams (C4 & Dynamic Views)

### 4.1 C4 Context

```mermaid
flowchart LR
    FP["Flight Planner / ATCC"] --> AISafe["AISafe Platform"]
    ME["Maintenance Engineer"] --> AISafe
    AU["Auditor (read-only)"] --> AISafe
    AD["Admin"] --> AISafe
    AISafe --> KC["Keycloak (OAuth2/OIDC)"]
```

### 4.2 C4 Container

```mermaid
flowchart TB
    Client["REST Clients (Postman / Newman / k6)"] --> Envoy["Envoy Entry (TLS)"]
    Envoy --> AM["aircraft-maintenance (3 replicas, mTLS)"]
    Envoy --> AR["airports-routes (3 replicas, mTLS)"]
    Envoy --> FO["flight-ops (3 replicas, Blue-Green, mTLS)"]
    FO --> MQ["RabbitMQ Quorum Cluster (TLS)"]
    AR --> MQ
    AM --> MQ
    FO --> PGF["PostgreSQL: sagas (shared)"]
    AR --> PGA["PostgreSQL: departure_slots (shared)"]
    AM --> PGM["PostgreSQL: aircraft_events (shared)"]
    AM -.-> KC["Keycloak (JWT / JWKS / Client Credentials)"]
    AR -.-> KC
    FO -.-> KC
    FO -.-> OTEL["Jaeger (OTLP HTTP :4318)"]
    AR -.-> OTEL
    AM -.-> OTEL
    Prom["Prometheus"] --> FO
    Prom --> AR
    Prom --> AM
    Prom --> Envoy
    Prom --> MQ
    Graf["Grafana"] --> Prom
    Graf --> Loki["Loki (via Fluent Bit)"]
    Graf --> OTEL
```

### 4.3 C4 Component — SFO Saga Orchestrator (`flight-ops`)

```mermaid
flowchart TB
    C2["FlightController (v2, Deprecation/Sunset)"] --> UC["ScheduleFlightUseCase"]
    C3["FlightV3Controller (v3, A3 status object)"] --> UC
    UC --> SP["SagaStatePort / SagaStateService"]
    SP --> SR["SagaInstanceRepository (SharedDatabase)"]
    UC --> SLOT["SlotReservationPort / MessagingSlotReservation"]
    UC --> FL["Fleet (MessagingFleet / HttpFleet)"]
    UC --> MET["SagaMetrics (Micrometer)"]
    REC["SagaRecoveryService"] --> SR
    REC --> SLOT
    REC --> FL
    REC --> MET
    SLOT --> RES["AirportsRoutesResilience (Resilience4j G=7)"]
    FL --> RES
```

### 4.4 SFO Saga Sequence — Success & Compensation

```mermaid
sequenceDiagram
    participant Client
    participant FO as flight-ops
    participant SDB as PostgreSQL (sagas)
    participant AR as airports-routes
    participant AM as aircraft-maintenance

    Client->>FO: POST /api/v3/flights
    FO->>FO: T1 (own tx): save flight PENDING
    FO->>SDB: startSaga (IN_PROGRESS, T1_PENDING)
    FO->>SDB: markSlotPending (intent)
    FO->>AR: T2 AMQP slot.reserve (with traceparent)
    alt Slot reserved
        AR-->>FO: RESERVED
        FO->>SDB: markSlotReserved (T2_SLOT_RESERVED)
        FO->>SDB: markAircraftPending (intent)
        FO->>AM: T3 AMQP flightcopy.record (SCHEDULED)
        alt Aircraft reserved
            AM-->>FO: 200 OK
            FO->>SDB: markAircraftReserved (T3_AIRCRAFT_RESERVED)
            FO->>AR: C5 AMQP flightcopy.record
            FO->>FO: T4 (own tx): mark flight SCHEDULED
            FO->>SDB: markCompleted (COMPLETED)
            FO-->>Client: 201 Created (status.code = CONFIRMED)
        else Conflict or reply lost
            AM--xFO: 409 / timeout
            FO->>AM: Compensate T3 (CANCELED copy, idempotent)
            FO->>AR: Compensate T2 (slot.release, idempotent)
            FO->>FO: Compensate T1 (own tx: CANCELED)
            FO->>SDB: markCompensated
            FO-->>Client: 409 / 503
        end
    else Slot rejected or reply lost
        AR--xFO: REJECTED / timeout
        FO->>AR: Compensate T2 if reply lost (slot.release)
        FO->>FO: Compensate T1 (own tx: CANCELED)
        FO->>SDB: markCompensated
        FO-->>Client: 409 / 503
    end
```

### 4.5 SFO Saga State Machine

```mermaid
stateDiagram-v2
    [*] --> T1_PENDING: T1 saved PENDING
    T1_PENDING --> T2_SLOT_RESERVED: T2 RESERVED
    T1_PENDING --> COMPENSATING: T2 rejected or lost
    T2_SLOT_RESERVED --> T3_AIRCRAFT_RESERVED: T3 accepted
    T2_SLOT_RESERVED --> COMPENSATING: T3 rejected or lost
    T3_AIRCRAFT_RESERVED --> COMPLETED: C5 + T4 SCHEDULED
    T3_AIRCRAFT_RESERVED --> COMPENSATING: C5 conflict or error
    COMPENSATING --> COMPENSATED: T3, T2, T1 undone
    COMPLETED --> [*]
    COMPENSATED --> [*]
```

## 5. Resilience Table (WP3)

| Interaction | Failure Modes | Patterns Applied | Configuration (G = 7) | Rationale |
|---|---|---|---|---|
| `flight-ops → airports-routes` (HTTP/AMQP T2, C2, C5) | Latency, outage, broker timeout | Timeout, Bulkhead, Circuit Breaker, Retry (exp backoff + jitter), Fallback | **3 attempts** (100ms base, 2x, 0.5 jitter), **50%** failure rate over **17 calls**, **950 ms** timeout, bulkhead 10 concurrent / 100 ms wait | Mandatory Table 1 values; domain 404/409 bypass retry and CB |
| `flight-ops` query side when `airports-routes` CB is OPEN | Downstream outage | Fallback (last-known cache + stale headers) | `X-Data-Stale: true`, `X-Stale-Source: airports-routes`, `Warning: 110 - "Response is Stale"` | Keeps reads available while clearly flagging stale data |
| `flight-ops` command side when `airports-routes` CB is OPEN | Downstream outage | Fail-fast | `503 Service Unavailable`, `Retry-After: 30` | Prevents starting doomed SFO Sagas |
| AMQP dead letters | Poison message / expired command | Retry, then DLQ (`aisafe.dead-letter`, `<service>.dead-letter`) | listener retry: **3 attempts**, after 1 s and 2 s; then `default-requeue-rejected = false`; `delivery-limit = 5` for a consumer that dies holding the message; commands expire after 5 s | A failure that passes (a busy database) does not lose the event; one that stays stops after 3 s instead of looping. Inspected and reprocessed with `deploy/dead-letters.py` (5.1) |

### 5.1 Dead Letters: Inspecting and Reprocessing

`deploy/dead-letters.py` reads the dead-letter queues through the RabbitMQ management API
(`deploy/README.md`, "Dead letters", has the commands for compose and for the cluster):

1. `list` gives the number of messages of each `<service>.dead-letter`.
2. `show <service>` gives each one without taking it out: event or command, the queue it died in
   (`x-death`), the reason (`rejected` after the 3 attempts, `expired` for a command nobody took),
   when, and the correlation id, to find it in the logs and in Jaeger.
3. After the cause is fixed, `reprocess <service>` takes the messages out, copies them to
   `deploy/.dead-letters/`, and sends each event back to the read-model queue of the one replica that
   could not apply it (the default exchange, by queue name), not to every replica again. An event
   applied twice changes nothing: a read model keeps a row only when the event is newer than it
   (stamps of Assignment 2). One that fails again comes back after its 3 attempts, marked as sent
   back before.
4. Commands are not sent again: their sender gave up after 5 s, and a Saga then compensated, so
   nobody waits for the answer. They stay for `show`; `discard <service>` empties the queue.

Verified in compose: a malformed event published on `aircraft-maintenance.events` reached the
dead-letter queue of each of the 9 replicas' queues after 3 attempts (`Retry Policy Exhausted` in
their logs); `show` gave its queue, reason and correlation id; `reprocess` sent each back to its own
replica, where it failed again and returned marked as reprocessed. A valid event put in
`flight-ops.dead-letter` as if it had died on `flight-ops-0` was applied by `flight-ops-0` alone on
`reprocess`, and a command was kept in its queue until `discard`.


### 5.2 Failure Experiments

Both were run with `deploy/compose/experiment.py`, in the compose environment of `deploy/compose/up.sh`
(three replicas of each service, the three PostgreSQL stores, RabbitMQ, Keycloak), on 23 December 2026.
Each run sends SFO Sagas without pause from 4 clients for 90 s, each Saga for its own aircraft (CS-TKA or
CS-TKC) and day, so that no rule of T2 or T3 refuses it in the steady state, and reads CS-TKA once a
second. The fault starts at 20 s and ends at 50 s. Afterwards the runner waits for no Saga to be left
halfway and compares, for every flight of the run, the v3 status in flight-ops with the last decision in
the aircraft's event stream (`GET /api/v3/aircraft/{id}/events`). The summaries, with every request and
read, are in `docs/report/experiments/`; the correlation ids lead to the traces (trace id from the logs).

**Steady state**, the same for both: every Saga answered 201 and `CONFIRMED`, p95 between 0.2 and 0.3 s;
every read 200; afterwards every `CONFIRMED` flight has its aircraft reserved, and no reservation is left
without a `CONFIRMED` flight.

#### Experiment 1: a participant instance stopped in the middle of SFO Sagas

- **Hypothesis.** The orchestrator gets no answer to a T3 held by the stopped replica, sends it once more
  after 5 s, and another replica decides it on the aircraft's stream, so the Saga goes on about 5 s late.
  When the stopped replica comes back, the first copy of the command is decided again and changes nothing
  (idempotent T3, ADR 0010). No Saga is left halfway, and nothing needs to be done to recover.
- **Fault.** `docker pause` of `aircraft-maintenance-1`, one of the three replicas that take the T3
  commands: every process of it is stopped (SIGSTOP) with the command it has taken, unanswered, which a
  kill would not guarantee (a T3 takes a few milliseconds). `docker unpause` 30 s later.
- **Observed** (run `participant-20261223T163913`). 2420 Sagas, all 201 and `CONFIRMED`; p95 0.14 s
  during the fault. The Saga of flight 1901, sent at 16:39:33.291Z, just as the replica stopped, waited
  5.1 s: its T3 was decided by `aircraft-maintenance-0` at 16:39:38.348Z, after the orchestrator sent it
  once more, and decided again by `aircraft-maintenance-1` at 16:40:03.311Z, when it came back, without
  any new event (the only T3 of the run decided twice). Correlation id
  `65ef8f9e-aabf-468f-b4aa-22dee299bade`, trace `1773c93ecf303a8c0448241ad50c2cd0`. After the run,
  2420 flights `CONFIRMED` and 2420 `AircraftReserved`: the invariants hold.
- **Other observations.** The reads of CS-TKA through the compose entry took up to 27 s during the pause:
  nginx sends a request to the stopped replica and waits for it up to its default read timeout of 60 s
  (they ended when the replica came back). The k3s entry (Envoy) gives up
  after 5 s and tries another replica (`per_try_timeout`). Two Sagas sent at 16:40:28.95Z, 25 s after
  the replica came back, took 4.4 and 5.3 s; their T3 was decided at once on the two other replicas, and
  the time was spent before it, while the flight's events also reached the other replicas 1 to 2 s late,
  which points to the broker. The cause was not established.

#### Experiment 2 (F2): the database of Aircraft & Maintenance unavailable during SFO Sagas

- **Hypothesis.** Without its database, aircraft-maintenance cannot decide T3 and answers it with an
  error; the orchestrator compensates T2 and T1, and the client gets 503 within the 5 s the orchestrator
  waits for T3, with no flight left halfway. The release of T3 that cannot be stored either is kept by
  flight-ops and sent again until it is. Reading an aircraft still answers, from the replica's projection
  (ADR 0009). When the database is back, Sagas are confirmed again without any action, and no reservation
  is left without its `CONFIRMED` flight.
- **Fault.** `docker stop` of `postgres-aircraft-maintenance`, the event store shared by the three
  replicas; `docker start` 30 s later.
- **First run: hypothesis refuted.** Consistency held, but the refusals took 15 to 20 s, the reads 30 s,
  and the Sagas almost stopped: with the database down, each request waited Hikari's default of 30 s for
  a connection, holding a consumer of the T3 commands that long, and was answered after the orchestrator
  had given up. The pool of the shared stores (`SharedDatabase`, also used by the slots of
  airports-routes and the Sagas of flight-ops) now waits 1 s, well within the 5 s of a command.
- **Observed after the change** (run `database-20261223T164044`). The 35 Sagas sent during the fault
  were all refused with 503 ("aircraft-maintenance is not available, try again"), p50 4.0 s and
  p95 5.5 s, so the hypothesis holds at p50 and is just missed at p95: a T3 and its resend wait 1 s each
  for a connection, and the three replicas' consumers are shared by the 4 clients and by the releases
  sent again. For example the Saga with correlation id `db1b942a-1e70-4d51-88db-4ed0ac2eebc2` (trace
  `a76fa3f0f0ec7e78ebf1ee27df8e1dcc`), sent at 16:41:08.596Z, was refused in 4.0 s. Every read of
  CS-TKA answered 200, in 1.0 s, from the projection ("Event store unavailable, aircraft CS-TKA read from
  the projection" in the logs); the reads were fast again 5 s after the database was started, the time
  PostgreSQL takes to start. 686 Sagas after the fault, 685 confirmed. After the run, 1135 flights
  `CONFIRMED` with 1135 `AircraftReserved`, and 38 `ABORTED` with 38 `AircraftReleased` (the releases
  stored once the database was back): the invariants hold.

The dashboard captures asked by the brief are taken when the same runs are repeated in the k3s cluster,
where Prometheus, Grafana and Jaeger run (section 6); the compose environment has none of them.

## 6. Observability (WP2)

- **Structured JSON logs:** `FlexibleConsoleEncoder` in `common/src/main/resources/logback-spring.xml` delegates to Spring Boot's `StructuredLogEncoder` whenever `logging.structured.format.console` is set (`LOG_FORMAT=logstash` by default on all 3 services), outputting JSON to stdout with MDC fields (`traceId`, `spanId`, `nodeId`, `correlationId`, `sagaId`), shipped by Fluent Bit to Loki. When empty or `plain`, it falls back to the plain console pattern (used in unit tests).
- **Metrics (`/actuator/prometheus` on management port `9090`):**
  - `aisafe_saga_started_total`
  - `aisafe_saga_finished_total{outcome="completed"}` and `{outcome="compensated"}` (both registered at startup)
  - `aisafe_saga_duration_seconds` histogram
  - `resilience4j_circuitbreaker_state{name="airports-routes",state=...}`
  - Envoy request rate, error rate and p50/p95/p99 + RabbitMQ queue depths (already scraped in `deploy/observability/prometheus.yml`).
- **Distributed tracing:** `spring-boot-starter-opentelemetry` exports traces over OTLP HTTP via Spring Boot 4's `management.opentelemetry.tracing.export.otlp.endpoint` (`http://jaeger.observability:4318/v1/traces`). W3C `traceparent` propagates across HTTP calls, RabbitMQ (`spring.rabbitmq.template.observation-enabled=true`, `spring.rabbitmq.listener.simple.observation-enabled=true`, and `CommandBus`'s reply `RabbitTemplate`), and Resilience4j's `TimeLimiter` virtual thread via `ContextSnapshotFactory.getInstance().captureAll()` so **T2 (`slot.reserve`) stays inside the parent HTTP trace**.
- **Alerts (`deploy/observability/alerts.yml`):** `SagaCompensationRateHigh` (> 5% over 5m), `CircuitBreakerOpen` (> 1m, incl. `half_open`), `LatencyP95High` (p95 > 500 ms over 5m for 1m).
