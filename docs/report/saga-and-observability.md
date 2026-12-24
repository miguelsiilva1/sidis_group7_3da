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
| **T3** | `aircraft-maintenance` | Compensable | Reserve aircraft instance (`flightcopy.record` via AMQP) on the aircraft's stream in the shared `aircraft_event` store, enforcing 37 min turnaround, maintenance windows and **R1** max 4/day UTC ([ADR 0010](../adr/0010-aircraft-reservation-t3.md)) | Send `CANCELED` copy (version + 1, idempotent) |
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

**Multi-replica isolation guarantee (T3 + `flight-ops` save guard):** in `flight-ops`, the `synchronized` lock in `ScheduleFlightUseCase` is per JVM and `uk_flight_aircraft_departure` only prevents identical start timestamps on one H2 database, so two overlapping requests hitting different replicas can both pass T1 (and `ScheduledFlightJpaRepository.save` now refuses to overwrite an active flight when inserting a new one or applying another canceled flight). The **authoritative cross-replica guarantee** lives in **T3** (`aircraft-maintenance`, [ADR 0010](../adr/0010-aircraft-reservation-t3.md)): reservations are appended to the aircraft's event stream in the shared PostgreSQL store (`aircraft_event`) with **expected-version optimistic concurrency** (re-reading and re-checking up to 10 times on conflict), enforcing the 37 min turnaround, maintenance windows and **R1** (max 4 departures per UTC day) so two overlapping Sagas on any replicas never both reserve the aircraft (4th countermeasure: a version check, see [event-sourcing.md](event-sourcing.md)).

Unit test proof (single-replica concurrency): `ScheduleFlightSagaP3Test.twoConcurrentOverlappingSagasNeverBothSucceed` runs two concurrent overlapping requests against the **same** `ScheduleFlightUseCase` instance and verifies one succeeds and the other is rejected (`409`). Across replicas: `AircraftEventSourcingIntegrationTest.ensureOverlappingFlightsAskingAtOnceAreNeverBothReserved` sends 6 overlapping T3 commands at once to the shared store, and exactly one is reserved. The T3 rules are covered by `RecordFlightCopyUseCaseTest`, and the expected-version append by `JdbcAircraftEventStoreContract`.

### 2.4 Idempotency Under Duplicate Delivery (WP1 d)

- **T2 (`slot.reserve` / `slot.release`):** `ReserveDepartureSlotUseCase` looks up `flightOperationId` before allocating a slot; a duplicate `slot.reserve` returns the already-held slot without consuming another (`DepartureSlotUseCasesTest.ensureRepeatedRequestAnswersWithTheSameSlot`). `ReleaseDepartureSlotUseCase` returns `RELEASED` even when the slot is already freed (`ensureReleaseOfASlotNotHeldStillAnswersReleased`). The release is kept (`released_flight_operation`, [ADR 0002](../adr/0002-departure-slot-capacity.md)), so a copy of `slot.reserve` delivered after the compensation is refused (`ALREADY_RELEASED`) and takes no slot (`ensureReservationRepeatedAfterTheReleaseTakesNoSlot`); a reservation and its release at the same moment never leave the slot held (`SlotStoreContract.ensureAReservationAndItsReleaseAtTheSameMomentNeverLeaveTheSlotHeld`, on H2 and PostgreSQL).
- **T3 (`flightcopy.record` to `aircraft-maintenance`):** the decision is kept per flight in the aircraft's stream; a repeated reservation, refusal or release answers the same and appends nothing (`RecordFlightCopyUseCaseTest.ensureARepeatedReservationChangesNothing` and the two after it). In experiment 1 (5.2) a T3 was decided twice, without a new event.
- **C5 (`flightcopy.record` to `airports-routes`):** carries the flight's `version` so older/duplicate copies do not overwrite newer state (compensations send `version + 1`).

**Live demonstration** (author: Diogo Nogueira). `deploy/compose/duplicate.py` binds a queue of its own to the commands exchange while two Sagas run for one aircraft: A, confirmed, and B, 20 minutes after A lands, refused in T3 by the 37 min turnaround, so T2 is compensated. Every command the two Sagas sent (T2 `slot.reserve` and `slot.release`, T3 and C5 `flightcopy.record`) is then published twice more exactly as flight-ops sent it (same body and headers, as the RabbitMQ user `flight-ops` over mutual TLS), and the state is read after each one: the aircraft's events, the departure slots and the flights' v3 status.

- The first run ([duplicate-20261224T103608](experiments/duplicate-20261224T103608/summary.md)) refuted idempotency of T2: the copy of `slot.reserve` of the aborted flight took slot 1 again after its release, because the release deleted the only record of the flight. The T3 and C5 copies changed nothing.
- With the release kept, the second run ([duplicate-20261224T104448](experiments/duplicate-20261224T104448/summary.md)) changed nothing: each copy got the same answer both times (the T2 copy of the aborted flight `REJECTED`, `ALREADY_RELEASED`; the T3 copy of it 409 with the turnaround reason), the aircraft's stream stayed at 6 events, the slot store at 1 row, and the flights `CONFIRMED` and `ABORTED`.
- A copy older than 5 s is not delivered at all: every command expires in its queue after the time its sender waits (`aisafe.commands.timeout-ms`).
- It runs in compose only: the runner publishes as `flight-ops` from the laptop, and the k3s cluster does not publish the broker's AMQP port outside its node. The handlers and their idempotency are the same images in both environments.

## 3. Choreographed Saga Design: GAUM (Designed, Not Implemented)

**Authors:** Vasco Magolo (first draft), Diogo Nogueira.

*Ground Aircraft for Unscheduled Maintenance*: an unscheduled maintenance record grounds the aircraft,
cancels its future flights (not reassigned) and releases their departure slots. There is no
coordinator; each service reacts to the others' events over the channels that exist today (each
service's `<service>.events` exchange, a durable queue per consumer, retries and a dead-letter queue).

### 3.1 Events, Publishers and Consumers

| Event (routing key) | Publisher | Consumers | Content |
|---|---|---|---|
| `AircraftGrounded` (`aircraft.grounded`) | `aircraft-maintenance`, from the aircraft's event stream | `flight-ops` | registration, maintenance record id (the GAUM id), grounded from, expected end |
| `FlightOperationCanceled` (`flight.canceled`) | `flight-ops`, from its outbox, one per flight | `airports-routes`, `aircraft-maintenance` | flight id, aircraft, departure, reason `AIRCRAFT_GROUNDED`, GAUM id |
| `DepartureSlotReleased` (`slot.released`) | `airports-routes` | none; it closes the flow in the logs | flight id, airport, hour, GAUM id |
| `AircraftReturnedToService` (`aircraft.returned`) | `aircraft-maintenance`, from the stream | `flight-ops` (stops treating the aircraft as grounded) | registration, maintenance record id |

The GAUM id travels in every event and is logged as the Saga id.

### 3.2 Local Transactions and Compensations

| Service | On | Local transaction | Compensation |
|---|---|---|---|
| `aircraft-maintenance` | a new `UNSCHEDULED` record (`MAINTENANCE_ENGINEER`) | append `MaintenanceWindowSet` and `AircraftGrounded` (new status `GROUNDED`) in one append, with the expected version | record cancelled or completed: append `AircraftReturnedToService` |
| `flight-ops` | `AircraftGrounded` | mark `CANCELED` every later `PENDING` or `SCHEDULED` flight of the aircraft, one `FlightOperationCanceled` each in the outbox, one transaction | none: a cancelled flight stays cancelled |
| `airports-routes` | `FlightOperationCanceled` | release the slot (`ReleaseDepartureSlotUseCase`, idempotent), publish `DepartureSlotReleased` | none |
| `aircraft-maintenance` | `FlightOperationCanceled` | append `AircraftReleased` (the T3 compensation, idempotent) | none |

**Pivot, recovery and idempotency.** The pivot is the append of `AircraftGrounded`. The steps after it
cannot be refused by a rule, only retried, so the Saga recovers forward: a failing consumer retries 3
times, then the message waits in its dead-letter queue. The only compensation is
`AircraftReturnedToService`. A repeated `AircraftGrounded` finds the flights already cancelled, and a
repeated `FlightOperationCanceled` the slot free and the aircraft released.

**Against SFO Sagas at the same time.** One that reaches T3 after the grounding is refused there. One that
passed T3 just before still has its flight `PENDING`, which GAUM cancels; its T4 must therefore set
`SCHEDULED` only while the flight is still `PENDING`, and otherwise compensate T3 and T2 (idempotent).

### 3.3 Sequence

```mermaid
sequenceDiagram
    actor Eng as Maintenance engineer
    participant AM as aircraft-maintenance
    participant ES as Aircraft event store
    participant MQ as RabbitMQ
    participant FO as flight-ops
    participant AR as airports-routes

    Eng->>AM: POST /api/maintenance/records (UNSCHEDULED)
    AM->>ES: append MaintenanceWindowSet + AircraftGrounded (expected version)
    AM-->>Eng: 201 Created
    ES-->>AM: projection reads the new events
    AM->>MQ: aircraft.grounded
    MQ->>FO: aircraft.grounded
    FO->>FO: cancel future PENDING or SCHEDULED flights, outbox: flight.canceled per flight
    loop each cancelled flight
        FO->>MQ: flight.canceled
        par slot
            MQ->>AR: flight.canceled
            AR->>AR: release departure slot (idempotent)
            AR->>MQ: slot.released
        and aircraft
            MQ->>AM: flight.canceled
            AM->>ES: append AircraftReleased (idempotent)
        end
    end
    Note over AM,AR: A failing consumer retries 3 times, then the message waits in its dead-letter queue
    opt record cancelled or completed
        AM->>ES: append AircraftReturnedToService
        AM->>MQ: aircraft.returned
        MQ->>FO: aircraft.returned
    end
```

### 3.4 Orchestration (SFO) against Choreography (GAUM)

| | SFO, orchestrated | GAUM, choreographed |
|---|---|---|
| Who waits | the planner, for 201, 409 or 503 | nobody after the grounding |
| Steps | strict order, a refusal at T2 or T3 undoes the earlier ones | one fact, then independent reactions |
| State | one `saga_instance` row, resumed after a restart | the services' state and the queues between them |
| Coupling | `flight-ops` knows every participant | the publisher knows no consumer |

SFO is orchestrated because a user waits for one answer and a refusal must undo the earlier steps in
reverse order, which one owner of the Saga's state does reliably, even after a restart. GAUM is
choreographed because grounding cannot be refused once recorded, its reactions are independent and only
retried, and nobody waits for them: a coordinator would be one more component to keep available, with no
decision to take.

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
    AM --> PGM["PostgreSQL: aircraft_event (shared)"]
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

### 4.6 Deployment View (Kubernetes)

**Author:** Diogo Nogueira (from `deploy/manifests/` and `deploy/setup.sh`).

The delivered system runs on k3s. On one computer (`deploy/config.laptop.sh`) it is one node inside a
Docker container, whose ports 10441-10447 stand in for the virtual IPs; on three machines MetalLB
announces the virtual IPs and RabbitMQ runs 3 brokers. Every connection between pods uses mutual TLS
with the group's CA, and the readiness of each replica covers its H2, its shared PostgreSQL and RabbitMQ.

```mermaid
flowchart TB
    Client["Clients: Postman / Newman / k6"] -->|"HTTPS :10441-10443"| Entry
    Client -->|"HTTPS :10445"| KC
    Client -->|"HTTPS :10447"| Graf

    subgraph Node["k3s node (Docker container aisafe-k3s, or 3 VMs)"]
        subgraph NS1["namespace aisafe"]
            Entry["DaemonSet entry (Envoy): one per node, health check /readyz every 1 s"]
            subgraph Apps["StatefulSets of the services, 3 replicas each, own H2 per pod"]
                AM["aircraft-maintenance-0..2"]
                AR["airports-routes-0..2"]
                FO["flight-ops-0..2 (blue), flight-ops-green-3..5 during Blue-Green"]
            end
            PGM[("StatefulSet postgres-aircraft-maintenance: event store, 1 Gi PVC")]
            PGA[("StatefulSet postgres-airports-routes: departure slots, 1 Gi PVC")]
            PGF[("StatefulSet postgres-flight-ops: Saga state, 1 Gi PVC")]
            MQ["StatefulSet rabbitmq: 1 broker (3 on three machines), TLS :5671"]
            KC["StatefulSet keycloak: 1 instance"]
        end
        subgraph NS2["namespace observability"]
            Prom["Deployment prometheus + alerts"]
            Graf["Deployment grafana"]
            Loki["Deployment loki"]
            Jaeger["Deployment jaeger (all-in-one, OTLP :4318)"]
            FB["DaemonSet fluent-bit: container logs to Loki"]
        end
    end

    Entry --> AM & AR & FO
    AM --> PGM
    AR --> PGA
    FO --> PGF
    AM & AR & FO <--> MQ
    AM & AR & FO -.->|"JWKS, Client Credentials"| KC
    AM & AR & FO -.->|"traces"| Jaeger
    Prom -->|"scrape :9090"| AM & AR & FO
    FB --> Loki
    Graf --> Prom & Loki & Jaeger
```

Each pod of the services has a ConfigMap (the common settings), Secrets (certificates `tls-...`, the
client secret from `keycloak-realm`, the passwords from `aisafe-rabbitmq` and `aisafe-postgres`, made
by `setup.sh` and never stored in Git), liveness, readiness and startup probes on the management port
9090, and requests and limits of CPU and memory.

## 5. Resilience Table (WP3)

**Authors:** Vasco Magolo (the calls of `flight-ops` to `airports-routes` and the degradation), Diogo
Nogueira (the other interactions, 5.1 and 5.2).

Every interaction, HTTP or RabbitMQ. A pattern is applied where a failure is expected and its effect can
be bounded; a row without a breaker or a retry says why.

| Interaction | Failure Modes | Patterns Applied | Configuration (G = 7) | Rationale |
|---|---|---|---|---|
| `flight-ops → airports-routes` (HTTP/AMQP T2, C2, C5) | Latency, outage, broker timeout | Timeout, Bulkhead, Circuit Breaker, Retry (exp backoff + jitter), Fallback | **3 attempts** (100ms base, 2x, 0.5 jitter), **50%** failure rate over **17 calls**, **950 ms** timeout, bulkhead 10 concurrent / 100 ms wait | Mandatory Table 1 values; domain 404/409 bypass retry and CB |
| `flight-ops` query side when `airports-routes` CB is OPEN | Downstream outage | Fallback (last-known cache + stale headers) | `X-Data-Stale: true`, `X-Stale-Source: airports-routes`, `Warning: 110 - "Response is Stale"` | Keeps reads available while clearly flagging stale data |
| `flight-ops` command side when `airports-routes` CB is OPEN | Downstream outage | Fail-fast | `503 Service Unavailable`, `Retry-After: 30` | Prevents starting doomed SFO Sagas |
| `flight-ops → aircraft-maintenance`, T3 and its compensation (`flightcopy.record`, RabbitMQ) | no replica answers, its database down (F2), broker slow | Timeout, one resend, compensation, retry of the compensation | reply timeout and expiry **5 s**; resent **once**; a failed compensation sent again every **5 s**; a Saga left halfway claimed by any replica every **10 s** | T3 is idempotent (ADR 0010), so a resend is safe; the expiry stops a late decision. No breaker: three replicas share the queue, so one down is no outage |
| `aircraft-maintenance → its event store` (shared PostgreSQL) | database down | Timeout, Fallback | connection wait **1 s** (`SharedDatabase`); one aircraft read from the projection; writes and T3 fail; readiness goes down | Hikari's 30 s held the T3 consumers past the 5 s of a command (first F2 run) |
| `flight-ops → Saga store`, `airports-routes → slot store` (shared PostgreSQL) | database down | Timeout | connection wait **1 s**; readiness goes down | a request fails at once instead of holding a thread |
| Domain events of A2 (outbox to `<service>.events`) | broker down | Retry until published | outbox read every **500 ms** | an event waits in its service's database, never lost |
| `aircraft.*` events, from the event store | broker down, a replica stopping mid-batch | Retry from a checkpoint | every **500 ms** after the shared checkpoint | any replica publishes the batch again; read models ignore an older change |
| Read models of A2 | an event lost or late | Reconciliation | checked every **60 s**, full snapshot every **5 min** | repaired without anyone acting |
| Replica to replica over HTTP (A1, `/internal`) | peer down or slow | Timeout, Retry with backoff, Circuit Breaker per peer | connect **500 ms**, read **2 s** (writes **10 s**); **1** retry after **100 ms**; breaker opens after **3** failures for **10 s** | AP: a query is answered with the peers that answered |
| Service tokens (Keycloak) | Keycloak down or slow | Timeout, cache, Retry | connect **1 s**, read **3 s**; renewed at 4/5 of its life, the current one used until **5 s** before expiry | a token lasts 15 min, so Keycloak may be down for most of it |
| User token validation (JWKS) | Keycloak down | Timeout, cache | connect **1 s**, read **3 s**; keys kept in memory | Keycloak is needed only for a key not seen yet |
| Client → entry → replicas (Envoy in k3s, nginx in compose) | replica down or slow | Timeout, Retry on another replica, health check | k3s: `/readyz` every **1 s**; a GET tried on up to **3** replicas, **5 s** each; a write repeated only if it never reached one; compose: next replica on a connection error | a read is safe to repeat, a write may be applied already |
| AMQP dead letters | poison message, expired command | Retry, then DLQ (`<service>.dead-letter`) | **3 attempts**, after 1 s and 2 s; `delivery-limit = 5`; commands expire after 5 s | a passing failure loses nothing; a lasting one stops after 3 s (5.1) |

### 5.1 Dead Letters: Inspecting and Reprocessing

**Author:** Diogo Nogueira.

`deploy/dead-letters.py` works through the RabbitMQ management API (commands in `deploy/README.md`,
"Dead letters"): `list` counts the messages of each `<service>.dead-letter`; `show <service>` gives each
one without taking it out (event or command, the queue it died in, the reason, the correlation id);
after the cause is fixed, `reprocess <service>` saves them to `deploy/.dead-letters/` and sends each event
back to the read-model queue of the one replica that failed it, where applying it twice changes nothing.
Commands are not sent again, since their Saga has already compensated; `discard <service>` drops them.

Verified in compose: a malformed event reached the dead-letter queue of all 9 replicas after 3 attempts,
`show` gave its queue, reason and correlation id, and `reprocess` sent each back to its own replica; a
valid event was applied by its replica alone.


### 5.2 Failure Experiments

**Author:** Diogo Nogueira.

**Method.** `deploy/compose/experiment.py` sends SFO Sagas without pause from 4 clients for 90 s (each
on its own aircraft and day, so no rule refuses one) and reads CS-TKA once a second; the fault lasts from
20 s to 50 s. Afterwards it compares, for every flight, its v3 status with the last decision in the
aircraft's stream. Each experiment ran in compose (23 December) and in a fresh k3s cluster with
observability (24 December); every request, read and trace id is in `docs/report/experiments/`.

**Steady state:** every Saga 201 and `CONFIRMED` (p95 0.2 to 0.5 s), every read 200, every `CONFIRMED`
flight reserved and no reservation without one. These invariants held after all four runs.

#### Experiment 1: a participant instance stopped in the middle of SFO Sagas

- **Hypothesis.** A T3 held by the stopped replica is decided by another after the resend (5 s) or after
  the broker gives it back; a command decided twice changes nothing, and recovery needs no action.
- **Fault.** Compose: `docker pause aircraft-maintenance-1` (it holds its command unanswered), unpaused
  30 s later. k3s: `kubectl delete pod aircraft-maintenance-1 --force`, restarted by its StatefulSet.

| Run | Sagas | Answers during the fault | p95 during the fault | Twice decided | After the run |
|---|---|---|---|---|---|
| compose `participant-20261223T163913` | 2420 | all 201 | 0.14 s | 1 | 2420 `CONFIRMED`, 2420 reserved |
| k3s `participant-k3s-20261224T125858` | 1934 | all 201 | 0.28 s | 0 | 1934 `CONFIRMED`, 1934 reserved |

- **Observed.** The hypothesis holds. In compose, flight 1901 waited 5.1 s: `aircraft-maintenance-0`
  decided its T3 after the resend, and `aircraft-maintenance-1` decided it again with no new event when it
  came back. In k3s no Saga waited, because the killed replica's connection closed and the broker gave its
  command away at once; the ready replicas went from 3 to 2 for about 25 s.
- **Conclusion.** The idempotent T3 makes the resend safe. Reads waited up to 27 s in compose, where nginx
  keeps sending to the paused replica; Envoy checks `/readyz` every second, and every read answered.

#### Experiment 2 (F2): the database of Aircraft & Maintenance unavailable during SFO Sagas

- **Hypothesis.** T3 fails, the orchestrator compensates T2 and T1, and the client gets 503 within the 5 s
  of T3; a release that cannot be stored is kept by flight-ops and resent; recovery needs no action.
- **Fault.** The shared PostgreSQL stopped for 30 s (`docker stop`, or the StatefulSet scaled to 0).
- **First compose run: refuted.** Consistency held, but refusals took 15 to 20 s: each request waited
  Hikari's default 30 s for a connection. The shared stores now wait 1 s (`SharedDatabase`).

| Run | Sagas during the fault | Answers | p50 / p95 | Reads during the fault | After the run |
|---|---|---|---|---|---|
| compose `database-20261223T164044` | 35 | all 503 | 4.0 s / 5.5 s | all 200, from the projection | 1135 `CONFIRMED`, 38 `ABORTED` and released |
| k3s `database-k3s-20261224T130116` | 35 | all 503 | 3.9 s / 4.9 s | 26 of 30 refused (503) by the entry | 593 `CONFIRMED`, 39 `ABORTED` and released |

- **Observed.** The hypothesis holds at p50, and at p95 in k3s (in compose a T3 and its resend wait 1 s
  each, so p95 is just over 5 s). The trace in section 6 shows T3 failing after 1 s on two replicas and the
  compensation of T2. In k3s the readiness follows the store, so the ready replicas went 3 to 0 and back
  6 s after the database, and the entry refused the reads itself (ADR 0009). `LatencyP95High` and
  `SagaCompensationRateHigh` fired.
- **Conclusion.** A database down gives fast, explicit refusals, no inconsistency, and recovery by itself.

The cluster runs also corrected three memory limits in the manifests (Keycloak's heap, Jaeger's trace
store, Grafana); the limits still open are in [known-limitations.md](known-limitations.md).

## 6. Observability (WP2)

- **Structured JSON logs:** `FlexibleConsoleEncoder` in `common/src/main/resources/logback-spring.xml` delegates to Spring Boot's `StructuredLogEncoder` whenever `logging.structured.format.console` is set (`LOG_FORMAT=logstash` by default on all 3 services), outputting JSON to stdout with MDC fields (`traceId`, `spanId`, `nodeId`, `correlationId`, `sagaId`), shipped by Fluent Bit to Loki. When empty or `plain`, it falls back to the plain console pattern (used in unit tests).
- **Metrics (`/actuator/prometheus` on management port `9090`):**
  - `aisafe_saga_started_total`
  - `aisafe_saga_finished_total{outcome="completed"}` and `{outcome="compensated"}` (both registered at startup)
  - `aisafe_saga_duration_seconds` histogram
  - `resilience4j_circuitbreaker_state{name="airports-routes",state=...}`
  - Envoy request rate, error rate and p50/p95/p99 + RabbitMQ queue depths (already scraped in `deploy/observability/prometheus.yml`).
- **Distributed tracing:** `spring-boot-starter-opentelemetry` exports traces over OTLP HTTP via Spring Boot 4's `management.opentelemetry.tracing.export.otlp.endpoint` (`http://jaeger.observability:4318/v1/traces`). W3C `traceparent` propagates across HTTP calls, RabbitMQ (`spring.rabbitmq.template.observation-enabled=true`, `spring.rabbitmq.listener.simple.observation-enabled=true`, and `CommandBus`'s reply `RabbitTemplate`), and Resilience4j's `TimeLimiter` virtual thread via `ContextSnapshotFactory.getInstance().captureAll()` so **T2 (`slot.reserve`) stays inside the parent HTTP trace**.
- **Health checks** (Diogo Nogueira): liveness is the state of the application only, so a replica is not restarted because a database is down (restarting does not bring it back). Readiness (`/actuator/health/readiness`, and `/readyz` on the service port, which the Envoy entry checks every second) also includes the replica's H2 (`db`), the PostgreSQL its replicas share (`sharedStore`, `SharedStoreHealthIndicator`) and RabbitMQ (`rabbit`), as WP2 asks; without them Spring Boot puts only the application's state in readiness, which `ReadinessTest` showed (200 with the event store closed). A replica that cannot reach them leaves the entry until they are back.
- **Alerts (`deploy/observability/alerts.yml`):** `SagaCompensationRateHigh` (> 5% over 5m), `CircuitBreakerOpen` (> 1m, incl. `half_open`), `LatencyP95High` (p95 > 500 ms over 5m for 1m).

#### Dashboards, alerts and a complete trace

**Author:** Diogo Nogueira (the captures of the experiments of section 5.2, in the k3s cluster).

The dashboard `AISafe` (`deploy/observability/aisafe.json`, provisioned in Grafana) shows on one page the
firing alerts, the requests per second and the 5xx rate of each service, the p50, p95 and p99 latency of
each one against the 500 ms of the SLO, the Sagas ended and the share compensated over 5 minutes, the
circuit breakers not closed, the messages waiting in each queue, the replicas the entry sees as ready, and
the logs (Loki) that contain a trace id, Saga id or any text typed in its box; a `traceId` in a log line
opens the trace in Jaeger.

![The AISafe dashboard during F2 in k3s: alerts, requests, 5xx rate and latency](experiments/database-k3s-20261224T130116/grafana-1.jpg)

During F2 (above, 13:01:37 to 13:02:07 UTC) the 5xx rate of aircraft-maintenance and flight-ops rose and
the latency of both went above the 500 ms line; `LatencyP95High` and `SagaCompensationRateHigh` fired.
Below, the same run: the ready replicas of aircraft-maintenance went from 3 to 0 and back, and its
commands waited in their queue while the database was down.

![The AISafe dashboard during F2 in k3s: Sagas, queues and ready replicas](experiments/database-k3s-20261224T130116/grafana-2.jpg)

The trace below is one SFO Saga refused in F2, with its compensation, as one trace across the three
services (trace `16ee8065ebe60b9c73b7fe1ba10758b7`): the HTTP request to flight-ops, T2 sent to
airports-routes and received there, the T3 command received by `aircraft-maintenance-1` and failing after
1 s, the same command on `aircraft-maintenance-0`, and the compensation of T2 (`slot.release`) on
airports-routes, 13 spans in 2.2 s. The `traceparent` travels in the AMQP headers of each command, so the
consumers' spans are children of the orchestrator's.

![The trace of an SFO Saga refused in F2, with the compensation of T2, in Grafana's Jaeger view](experiments/database-k3s-20261224T130116/jaeger-saga-refused.jpg)
