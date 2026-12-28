# 0009 - The aircraft from its event stream: a projection on every replica, no A1 replication

**Status:** Accepted

## Context
Assignment 3 asks for the aircraft to be persisted with Event Sourcing: its state is never updated
in place, it is derived from an append-only stream of events, in a store shared by the replicas
([ADR 0007](0007-shared-stores.md)) so that the expected version is checked in one place. The read
models of Assignment 2 must be fed by projections of that stream and be rebuildable by replaying it.
Until now an aircraft lived in the H2 of its home replica and of the next one (A1 replication), and
each save published an `aircraft.*` event.

## Decision
- **One stream per aircraft**, keyed by its registration, in `aircraft_event` (`db/event-store`).
  Events of Assignment 3 so far: `AircraftRegistered`, `AircraftDetailsChanged`,
  `AircraftStatusChanged`, `AircraftRemoved`. A removed aircraft keeps its stream; registering it
  again continues the same stream.
- **Writes**: the use cases load the stream (latest snapshot and the events after it), decide, and
  append with the version they read. The stream's version is the aircraft's ETag. Appends take one
  row lock (`aircraft_event_lock`), so that the events become visible in the order of
  `global_position`, and each event's time is later than the previous one of its stream.
- **Snapshots** every 5 events (N = 5 + (7 mod 7)). One of another state schema is ignored and the
  state replayed from the events.
- **Audit**: each event records the principal of the JWT, the service it came through
  (`service:<name>` tokens) and the correlation id.
- **The aircraft table of every replica is a projection** of the whole store
  (`AircraftTableProjection`): an append is applied at once on the replica that made it, the
  others read the store every 500 ms after the last position they applied. Position 0 means from
  scratch (`POST /api/v3/aircraft/projections/rebuild`). The rest of the service (maintenance,
  flight copies, the other services' queries) reads this table as before. The same projection
  writes this replica's read model of aircraft (Assignment 2), so a replica that starts next to a
  store already written has every aircraft listed without waiting for messages.
- **One aircraft is read from its stream** (`GET /api/aircrafts/{id}`), on any replica, so the
  answer and its ETag are those an update is checked against. Only listings and reports read the
  projection. With the event store down, the projection answers instead.
- **The A1 replication of aircraft stops**: every replica has every aircraft from the store. The
  replication of the other entities is unchanged.
- **The `aircraft.*` events of Assignment 2 are a second projection** (`AircraftEventPublication`):
  one event of the store gives one message, published by whichever replica locks the shared
  checkpoint. Their stamp is the event's time, so the read models keep the latest change.
- **Schema evolution**: each event is stored with its schema version. A change to an event's fields
  raises its version and adds an upcaster from the previous one; old events are converted when
  read, never rewritten (`AircraftEventCodec`).

## Alternatives
- **Keep the A1 replication of aircraft next to the store**: two sources of the same state, which
  can disagree (a replica's copy against the stream), and the expected version could not be the
  ETag.
- **Publish the `aircraft.*` events from the use case**: the event store and the outbox are in two
  databases, so a crash between them loses or invents messages; from the store, a lost batch is
  published again from the checkpoint.
- **Projection per partition (home and next, as in A1)**: every replica would still have to ask the
  peers for listings; with the whole store shared, a complete local projection is cheaper.

## Consequences
- With the event store down, aircraft cannot change, but every replica keeps answering reads from
  its projection (experiment F2).
- Amended on 2026-12-24: the readiness of a replica includes the event store, as the brief asks of
  the database of an instance. In k3s, with the store down, the entry stops sending requests to the
  replicas within a few seconds and answers reads of aircraft with 503 itself; the projection only
  answers the requests a replica has already received, and every request in compose, whose entry
  has no health checks (F2 repeated in k3s, report 6.2).
- A replica's listings show another replica's change up to half a second later; reading the
  aircraft itself, or listing on the replica that made the change, shows it at once.
- Reads of one aircraft are never forwarded to a peer any more; the Postman tests of Assignments 1
  and 2 that expected it now expect the read to be answered where it arrives.
- A message may be published twice after a crash; the read models ignore a change that is not later
  than the one they hold.
