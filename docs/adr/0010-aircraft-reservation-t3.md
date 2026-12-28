# 0010 - Step T3 on the aircraft's stream: turnaround, R1 and planned maintenance

**Status:** Accepted

## Context
Step T3 of the SFO Saga reserves the aircraft for the flight's window. The brief asks for a
turnaround of 30 + G = 37 minutes against any other operation of the same aircraft, for no
maintenance due in that window, and, in variant R1, for at most 4 flight operations per aircraft
on the same UTC calendar day, rejected in T3. Two Sagas reserving the same aircraft for
overlapping windows must never both succeed, and a T3 message delivered twice must change nothing.

Until now aircraft-maintenance only stored the flight copy (contract C4) in the H2 of its home
replica, and refused it only when the aircraft was inactive or under maintenance. Two flights asking
for the same aircraft on two replicas, or on one, could both be accepted.

## Decision
- **The reservation is an event of the aircraft's stream** ([ADR 0009](0009-aircraft-event-sourcing.md)):
  `AircraftReserved`, `AircraftReservationRefused` (with the reason) and `AircraftReleased`. The
  command and its compensation stay as they are: `flightcopy.record` with the copy of the flight,
  answered 200 (reserved), 404 (no such aircraft) or 409 (refused); the same copy `CANCELED`
  releases the aircraft.
- **The rules**, checked against the reservations the stream holds (`AircraftSchedule`):
  - the window of the new flight, from departure to arrival, must start at least 37 minutes after
    the arrival of every other reserved flight of the aircraft, or end 37 minutes before its departure;
  - at most 4 reserved flights departing on the same UTC calendar day (variant R1). A flight is
    counted on the day of its departure, in UTC;
  - no maintenance planned in the window, read as: a maintenance record of the aircraft that is
    `PLANNED` or `IN_PROGRESS` and whose interval, from its start date (UTC) for its expected
    duration in minutes, overlaps the flight's window. The template intervals of the "maintenance
    due" report are not used: they say whether an aircraft is late now, not whether a future window
    is free;
  - and, as before, the aircraft must not be inactive or under maintenance.
- **The maintenance windows are in the same stream** (`MaintenanceWindowSet`,
  `MaintenanceWindowCleared`), written when a record is created, changes status or is deleted, by
  the replica that made the change. A maintenance planned while a flight asks for the aircraft is
  then checked against it with the same version, and the reverse.
- **Concurrency**: the use case reads the stream, decides, and appends with the version it read.
  When another change of the aircraft was stored first, the store refuses the append; the use case
  reads again and decides against it, up to 10 times (each refusal means one more change stored).
  So two overlapping flights asking at once on any replicas get one reservation and one refusal.
- **Idempotency**: the decision is kept per flight. The same copy again gets the same answer and
  appends nothing. A release that arrives before its reservation (the compensation overtook a
  slow T3) is recorded, and the late reservation is then refused. A copy already stored with the
  same or a newer version is answered as stored, without reading the stream.
- **Flights that already flew** (`IN_FLIGHT`, `COMPLETED`) are recorded as reserved without the
  checks: they happened, and count for the turnaround and the day of the next ones. Flights from
  the v2 API and the sample data take the same path, so T3 has one source.
- **Who**: the command runs as the service that sent it (`service:flight-ops`, the RabbitMQ user
  the broker checked), and that is the principal the event records.

## Alternatives
- **A table of reservations in PostgreSQL with an exclusion constraint** (`tstzrange` overlap):
  the database would refuse overlapping windows by itself, but the turnaround, the 4 flights of a
  UTC day and the maintenance windows are not expressible as one constraint, and the reservations
  would live outside the aircraft's stream, so they would not be part of its history nor of its
  state at an instant (`GET /api/v3/aircraft/{id}/state?at=`).
- **A lock on the aircraft while deciding** (`SELECT ... FOR UPDATE`): also correct, but every T3 of
  the aircraft waits for the one deciding, a replica that dies holding it delays the others until
  the database notices, and the statement asks for the expected version when appending (WP1 c),
  which already detects the conflict.
- **The rules in flight-ops, the orchestrator**: it has the flights, but not the maintenance of
  the aircraft, and two orchestrator replicas would still race. The statement places them in T3.
- **The "maintenance due" report as the maintenance window**: rejected as said above, it says
  whether an aircraft is late now, not whether a future window is free.

## Consequences
- The reservation events change neither the details nor the status of the aircraft, so no
  `aircraft.*` event of Assignment 2 is published for them. They do raise the stream's version,
  which is the aircraft's ETag: a `PUT` with an ETag read before a reservation gets 412 and must
  read the aircraft again.
- Snapshots got a new state schema (2, with the reservations and windows). Snapshots of version 1
  are ignored and their state replayed from the events.
- A flight's times are not sent again when it changes after T3, so the reservation keeps the
  window it was taken for.
