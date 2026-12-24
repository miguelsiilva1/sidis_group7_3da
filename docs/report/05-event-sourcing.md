# 5. Event Sourcing of the aircraft and step T3 (WP1)

**Author of this section:** Diogo Nogueira.

The aircraft aggregate of `aircraft-maintenance` is persisted with Event Sourcing: every change is an
event appended to the aircraft's stream, and the aircraft is what replaying it gives. The decisions are
in [ADR 0009](../adr/0009-aircraft-event-sourcing.md) (store, projections) and
[ADR 0010](../adr/0010-aircraft-reservation-t3.md) (the reservations of T3).

```mermaid
flowchart LR
    subgraph AM["aircraft-maintenance (3 replicas)"]
        UC["Use cases<br/>register, update, delete,<br/>T3 reserve and release,<br/>maintenance windows"]
        Q["GET /api/v3/aircraft/{id}/state?at=<br/>GET /api/v3/aircraft/{id}/events"]
        P1["Aircraft table and A2 read model<br/>(projection, every replica)"]
        P2["aircraft.* messages of A2<br/>(projection, one replica at a time)"]
    end
    ES[("PostgreSQL event store<br/>aircraft_event<br/>aircraft_snapshot")]
    MQ{{RabbitMQ}}
    UC -- "load: snapshot + later events" --> ES
    UC -- "append, expected version" --> ES
    Q -- "replay up to an instant" --> ES
    ES -- "after position p, every 500 ms" --> P1
    ES -- "after the shared checkpoint" --> P2
    P2 --> MQ
```

## 5.1 The events

One stream per aircraft, keyed by its registration (`CS-TKA`), numbered 1, 2, 3 and so on.

| Event | Appended by | Fields |
|---|---|---|
| `AircraftRegistered` | `POST /api/aircrafts`, import | model, manufacturing date, status, seats, range, features |
| `AircraftDetailsChanged` | `PATCH /api/aircrafts/{id}` | the same, without status |
| `AircraftStatusChanged` | the same update, when the status changes | status |
| `AircraftRemoved` | delete (registering it again continues the stream) | none |
| `AircraftReserved`, `AircraftReservationRefused` | T3 | flight id, departure, arrival (and the reason) |
| `AircraftReleased` | T3 compensation | flight id |
| `MaintenanceWindowSet`, `MaintenanceWindowCleared` | a maintenance record planned or in progress, then ended | record id (and start, end) |

The brief's `ReservationReleased` is `AircraftReleased` and `MaintenanceRecorded` is
`MaintenanceWindowSet`; `AircraftGrounded` and `AircraftReturnedToService` belong to the GAUM design
([section 4](04-gaum-saga.md)).

## 5.2 Requirements of WP1 c

- **A store of the service, shared by its replicas.** One PostgreSQL that only `aircraft-maintenance`
  reaches, so the expected version is checked in one place ([ADR 0007](../adr/0007-shared-stores.md)).
- **Optimistic concurrency.** A use case appends with the version it read, and
  `unique (stream_id, version)` lets only one of two writers append the next one. For a user the version
  is the ETag (412 when stale); T3 decides again on the new version, up to 10 times.
- **Who caused each event.** Each row keeps the JWT's `principal`, the service it came through (`via`)
  and the correlation id; `GET /api/v3/aircraft/{id}/events` returns this audit trail to `ADMIN` and
  `AUDITOR`.
- **A snapshot every 5 events** (`N = 5 + (7 mod 7)`); loading starts from the latest one.
- **A temporal query.** `GET /api/v3/aircraft/{id}/state?at=<instant>` replays up to the last event at or
  before the instant, from a snapshot, and names that version.
- **Projections, rebuilt from scratch.** The aircraft table and A2 read model of every replica, and the
  `aircraft.*` messages of A2, are projections read in order of `global_position` (every 500 ms).
  `POST /api/v3/aircraft/projections/rebuild` replays every event from position 0.
- **Schema evolution.** Each event keeps its schema version. A change of fields raises it and adds an
  upcaster to `AircraftEventCodec`, which converts stored events when read (a new `route` in
  `AircraftReserved` would be `null` in version 1 events); an unknown version is refused.

## 5.3 Step T3 on the aircraft's stream (WP1 a, d)

T3 appends the reservation to the aircraft's stream, so its rules (`AircraftSchedule`) see every
reservation whichever replica decides: a **turnaround of 37 min** (`30 + G`) around every other flight,
**R1** (at most **4 flights per aircraft on one UTC day**, by departure), **no maintenance** planned or in
progress in the window (ADR 0010), and the aircraft neither inactive nor under maintenance. A refusal
appends `AircraftReservationRefused` with its reason, and the orchestrator compensates T2 and T1; the
compensation of T3 appends `AircraftReleased`.

**Idempotency.** The decision is kept per flight in the stream: a repeated reservation, refusal or
release finds it, answers the same and appends nothing. A release that arrives before its reservation is
recorded, and the late reservation is refused. In experiment 1 ([section 6.2](06-resilience.md)) a T3 decided a second time
appended nothing.

## 5.4 Evidence

The tests run on H2 in PostgreSQL mode, and the store's contract also on PostgreSQL 18 (Testcontainers).

| Requirement | Test |
|---|---|
| expected version, snapshots | `JdbcAircraftEventStoreContract` (two concurrent appends, a snapshot every five events) |
| temporal query, audit trail | `AircraftEventSourcingIntegrationTest.ensureThePastStateAndTheHistoryAreAnswered` |
| projections and their rebuild | `ensureEventsOfAnotherReplicaAreProjected`, `ensureTheProjectionCanBeRebuiltFromScratch` |
| T3 rules, overlapping Sagas | `RecordFlightCopyUseCaseTest`, `ensureOverlappingFlightsAskingAtOnceAreNeverBothReserved` (6 at once: 1 reserved) |
| upcasting, repeated T3 | `AircraftEventCodecTest`, `ensureARepeatedReservationChangesNothing` and its refusal and release twins |

The Postman collection `aisafe-a3-saga` checks R1 end to end (the fifth flight of a day refused and
compensated), and `aisafe-a3-security` that `AUDITOR` reads the history and `FLIGHT_PLANNER` does not.
The limits are in [section 11](11-known-limitations.md).
