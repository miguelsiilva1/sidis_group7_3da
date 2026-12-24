# Report section: Event Sourcing of the aircraft and step T3 (WP1 c, a and d)

**Author of this section:** Diogo Nogueira.

The aircraft instance aggregate of `aircraft-maintenance` is persisted with Event Sourcing: no row of it
is ever updated. Every change is an event appended to the aircraft's stream, and the aircraft is what
replaying its stream gives. The decisions are in [ADR 0009](../adr/0009-aircraft-event-sourcing.md)
(the store, the projections, no A1 replication of aircraft) and
[ADR 0010](../adr/0010-aircraft-reservation-t3.md) (the reservations of step T3).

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

## The events

One stream per aircraft, keyed by its registration (`CS-TKA`), numbered 1, 2, 3 and so on.

| Event | Appended by | Fields |
|---|---|---|
| `AircraftRegistered` | register (`POST /api/aircrafts`), import | model, manufacturing date, status, seats, range, features |
| `AircraftDetailsChanged` | update (`PUT /api/aircrafts/{id}`) | model, manufacturing date, seats, range, features (all of them) |
| `AircraftStatusChanged` | update, when the status changes | status |
| `AircraftRemoved` | delete | none; the stream stays, and registering the aircraft again continues it |
| `AircraftReserved` | T3 (`flightcopy.record` from the SFO Saga) | flight id, departure, arrival |
| `AircraftReservationRefused` | T3, when a rule refuses the flight | flight id, departure, arrival, reason |
| `AircraftReleased` | T3 compensation (`CANCELED` copy) | flight id |
| `MaintenanceWindowSet` | a maintenance record planned or in progress | record id, start, end |
| `MaintenanceWindowCleared` | a maintenance record completed, canceled or deleted | record id |

The brief's examples map to these: `ReservationReleased` is `AircraftReleased`, and
`MaintenanceRecorded` is `MaintenanceWindowSet`. `AircraftGrounded` and `AircraftReturnedToService`
belong to the GAUM Saga, which is designed but not implemented (section 3 of
[saga-and-observability.md](saga-and-observability.md)); today a status change is
`AircraftStatusChanged`.

## Requirements of WP1 c

**A store owned by the service and shared by its replicas.** The events are in one PostgreSQL
(`postgres-aircraft-maintenance`), which only `aircraft-maintenance` reaches. The three replicas append
to it, so the expected version is checked in one place. In Assignment 2 each replica had its own
database; [ADR 0007](../adr/0007-shared-stores.md) justifies the change for this store and for the
Saga store of `flight-ops`.

**Optimistic concurrency.** A use case loads the stream, decides, and appends with the version it read.
The table has `unique (stream_id, version)`, so of two writers that read version 7, only one can append
version 8; the other gets `ConcurrencyException`. For a user this is the ETag: `If-Match` carries the
stream's version, and a stale one gets 412. A T3 command is decided again on the new version, up to 10
times, so two Sagas asking for the same aircraft at once are both decided, one after the other.
Appends also take one row lock (`aircraft_event_lock`), so that `global_position` is committed in
order and a projection reading "after position p" never misses an event.

**Who caused each event.** Every row records the `principal` of the JWT (for example `operator`), the
service it came through when another service sent it (`via`), and the correlation id. A T3 command is
sent with the service token of `flight-ops` (section "User token or service token" of
[security-and-deployment.md](security-and-deployment.md)), so its events record `service:flight-ops`
with `via` `flight-ops`; the correlation id leads to the Saga in `flight-ops`, which knows the user who
scheduled the flight. The sample data is recorded as `system`. The store is the audit trail: `GET /api/v3/aircraft/{id}/events` returns the
whole history with these fields, to `ADMIN` and `AUDITOR` only.

**A snapshot every 5 events** (`N = 5 + (7 mod 7)`). When an append reaches a version that is a
multiple of 5, the state after it is stored in `aircraft_snapshot`. Loading a stream starts from the
latest snapshot and replays only the events after it. A snapshot written with another state schema is
ignored and the state replayed from the events: this happened when T3 added the aircraft's schedule to
the state (state schema 2).

**A temporal query.** `GET /api/v3/aircraft/{id}/state?at=2026-12-23T16:00:00Z` finds the last event
of the stream at or before that instant, loads the latest snapshot up to it and replays the rest. Its
answer names the version and the instant. An aircraft that did not exist yet, or had been removed,
answers 404.

**Read models fed by projections, and rebuilt from scratch.**

- **The aircraft table of every replica** is a projection of the whole store. The replica that appends
  applies its event at once; the others read the store every 500 ms after the last position they
  applied. The same projection writes the replica's read model of aircraft from Assignment 2. The rest
  of the service (maintenance, listings, reports) reads this table as before.
- **The `aircraft.*` messages of Assignment 2**, which feed the read models of the other services, are
  a second projection. Whichever replica locks the shared checkpoint publishes the next batch, so one
  event gives one message.
- **Rebuilding.** `POST /api/v3/aircraft/projections/rebuild` (`ADMIN`) empties the replica's table and
  replays every event from position 0.

**Versioned events and a future change of their schema.** Each event is stored with its schema version
(all are version 1 today). When the fields of an event change, its version goes up and an upcaster
from the previous version is added to `AircraftEventCodec`. Events already stored are never rewritten:
when read, they go through the upcasters one version at a time, so the rest of the code knows only the
newest shape. For example, if `AircraftReserved` gained a `route` field, version 2 would be written
from then on, and an upcaster would add `"route": null` to the version 1 events as they are read. An
event of an unknown type, or of a version newer than the code knows, is refused instead of being
guessed (a replica of an older release reading the store).

## Step T3 on the aircraft's stream (WP1 a)

T3 reserves the aircraft for the flight's window by appending to the aircraft's stream, so the rules
are checked against every reservation, whichever replica decides. The rules, in `AircraftSchedule`:

- a **turnaround of 37 minutes** (`30 + G`) before and after every other reserved flight of the
  aircraft;
- variant **R1**: at most **4 flights per aircraft on one UTC day**, counted by the departure day;
- **no maintenance in the window**: the window must not overlap a maintenance record that is planned or
  in progress, from its start for its expected duration (ADR 0010 explains this reading);
- the aircraft must not be inactive or under maintenance.

A refused flight appends `AircraftReservationRefused` with the reason, and the orchestrator compensates
T2 and T1. The compensation of T3 is a `CANCELED` copy of the flight, which appends `AircraftReleased`.

**Idempotency (WP1 d).** RabbitMQ may deliver a command twice. T3 keeps its decision per flight in the
stream: a repeated reservation, refusal or release finds its decision already there, answers the same,
and appends nothing. A release that arrives before its reservation (the command was late) is recorded,
and the reservation that comes after it is refused, so a flight that was compensated never holds the
aircraft. In the first failure experiment (section 5.2 of
[saga-and-observability.md](saga-and-observability.md)), a T3 command was decided a second time when
the stopped replica came back, and no event was appended.

## Evidence

**Tests.** They run on H2 in PostgreSQL mode, and the store's contract also runs on a real
PostgreSQL 18 with Testcontainers.

| Requirement | Test |
|---|---|
| expected version | `JdbcAircraftEventStoreContract.ensureAnAppendExpectingAnOldVersionIsRefused`, `ensureOnlyOneOfTwoConcurrentAppendsWins` |
| snapshot every 5 events | `ensureASnapshotIsStoredEveryFiveEventsAndLoadingStartsFromIt`, `ensureTheSnapshotHoldsTheSameStateAsTheReplay` |
| temporal query | `ensureThePastStateIsTheOneAtThatInstant`, `AircraftEventSourcingIntegrationTest.ensureThePastStateAndTheHistoryAreAnswered` |
| principal of each event | `ensureEachEventRecordsWhoCausedIt` |
| projections and their rebuild | `ensureTheTableIsAProjectionWithTheStreamVersion`, `ensureEventsOfAnotherReplicaAreProjected`, `ensureTheProjectionCanBeRebuiltFromScratch` |
| upcasting | `AircraftEventCodecTest.ensureAnOlderSchemaIsUpcastWhenRead`, `ensureAnUnknownTypeOrNewerSchemaIsRefused` |
| T3 rules | `RecordFlightCopyUseCaseTest.ensureTheTurnaroundOf37MinutesIsKept`, `ensureAFifthFlightOnTheSameUtcDayIsRefused`, `ensureAFlightDuringPlannedMaintenanceIsRefused` |
| overlapping Sagas never both reserved | `AircraftEventSourcingIntegrationTest.ensureOverlappingFlightsAskingAtOnceAreNeverBothReserved` (6 at once on the shared store: 1 reserved, 5 refused) |
| repeated T3 changes nothing | `ensureARepeatedReservationChangesNothing`, `ensureARepeatedRefusalGetsTheSameAnswerAndChangesNothing`, `ensureARepeatedReleaseChangesNothing` |

**Postman**, run by `deploy/compose/test.sh`: the `aisafe-a3-saga` collection books five flights of one
aircraft on one day and checks that the fifth is refused with its reason kept in the stream, and
compensated (R1). The `aisafe-a3-security` collection checks that `AUDITOR` reads the event history
and `FLIGHT_PLANNER` does not.

## Limits

- With the event store down, an aircraft cannot change and T3 refuses every flight. Reads are answered
  from the replica's projection in compose; in k3s the readiness of the replicas follows the store, so
  the entry refuses them with 503 (experiment F2, ADR 0009).
- A replica's listings show a change made on another replica up to half a second later. Reading the
  aircraft itself always comes from its stream.
- The events of T3 name the service, not the planner: finding who scheduled a flight takes the
  correlation id to `flight-ops`.
