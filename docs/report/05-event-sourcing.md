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
| `AircraftRegistered` | register (`POST /api/aircrafts`), import | model, manufacturing date, status, seats, range, features |
| `AircraftDetailsChanged` | update (`PATCH /api/aircrafts/{id}`) | model, manufacturing date, seats, range, features (all of them) |
| `AircraftStatusChanged` | update, when the status changes | status |
| `AircraftRemoved` | delete | none; the stream stays, and registering the aircraft again continues it |
| `AircraftReserved` | T3 (`flightcopy.record` from the SFO Saga) | flight id, departure, arrival |
| `AircraftReservationRefused` | T3, when a rule refuses the flight | flight id, departure, arrival, reason |
| `AircraftReleased` | T3 compensation (`CANCELED` copy) | flight id |
| `MaintenanceWindowSet` | a maintenance record planned or in progress | record id, start, end |
| `MaintenanceWindowCleared` | a maintenance record completed, canceled or deleted | record id |

The brief's `ReservationReleased` is `AircraftReleased` and `MaintenanceRecorded` is
`MaintenanceWindowSet`; `AircraftGrounded` and `AircraftReturnedToService` belong to the GAUM design
([section 4](04-gaum-saga.md)).

## 5.2 Requirements of WP1 c

- **A store owned by the service and shared by its replicas.** One PostgreSQL that only
  `aircraft-maintenance` reaches; the three replicas append to it, so the expected version is checked in
  one place ([ADR 0007](../adr/0007-shared-stores.md)).
- **Optimistic concurrency.** A use case loads the stream, decides and appends with the version it read;
  `unique (stream_id, version)` lets only one of two writers that read version 7 append version 8. For a
  user the version is the ETag (`If-Match`, 412 when stale); a T3 command is decided again on the new
  version, up to 10 times. A row lock on appends (`aircraft_event_lock`) commits `global_position` in
  order, so a projection reading "after position p" never misses an event.
- **Who caused each event.** Each row keeps the JWT's `principal`, the service it came through (`via`)
  and the correlation id. T3 events record `service:flight-ops`; the correlation id leads to the Saga,
  which knows the planner. `GET /api/v3/aircraft/{id}/events` returns this audit trail to `ADMIN` and
  `AUDITOR` only.
- **A snapshot every 5 events** (`N = 5 + (7 mod 7)`), stored when an append reaches a multiple of 5.
  Loading starts from the latest snapshot; one of another state schema is ignored and the events replayed.
- **A temporal query.** `GET /api/v3/aircraft/{id}/state?at=<instant>` replays the stream up to the last
  event at or before the instant (from a snapshot) and names that version; 404 if the aircraft did not
  exist then.
- **Projections, rebuilt from scratch.** The aircraft table of every replica, and with it the A2 read
  model, is a projection of the whole store (the appending replica applies its event at once, the others
  read the store every 500 ms). The `aircraft.*` messages of A2 are a second projection, published by the
  replica that locks a shared checkpoint. `POST /api/v3/aircraft/projections/rebuild` replays every
  event from position 0.
- **Schema evolution.** Each event keeps its schema version (all 1 today). A change of fields raises it
  and adds an upcaster to `AircraftEventCodec`; stored events are never rewritten but converted when
  read. If `AircraftReserved` gained a `route`, version 2 would be written and an upcaster would add
  `"route": null` to version 1 events. An unknown type or a newer version is refused, not guessed.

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
| expected version | `JdbcAircraftEventStoreContract.ensureOnlyOneOfTwoConcurrentAppendsWins` |
| snapshots | `ensureASnapshotIsStoredEveryFiveEventsAndLoadingStartsFromIt` |
| temporal query, history | `AircraftEventSourcingIntegrationTest.ensureThePastStateAndTheHistoryAreAnswered` |
| principal | `ensureEachEventRecordsWhoCausedIt` |
| projections, rebuild | `ensureEventsOfAnotherReplicaAreProjected`, `ensureTheProjectionCanBeRebuiltFromScratch` |
| upcasting | `AircraftEventCodecTest.ensureAnOlderSchemaIsUpcastWhenRead` |
| T3 rules | `RecordFlightCopyUseCaseTest` (turnaround, fifth flight of a day, maintenance) |
| overlapping Sagas | `ensureOverlappingFlightsAskingAtOnceAreNeverBothReserved` (6 at once: 1 reserved) |
| repeated T3 | `ensureARepeatedReservationChangesNothing`, `...RefusalGets...`, `...ReleaseChangesNothing` |

The Postman collection `aisafe-a3-saga` checks R1 end to end (the fifth flight of a day refused and
compensated), and `aisafe-a3-security` that `AUDITOR` reads the history and `FLIGHT_PLANNER` does not.
The limits are in [section 11](11-known-limitations.md).
