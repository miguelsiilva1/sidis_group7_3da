# 0002 - Slot capacity kept by a unique constraint, not by locks

**Status:** Accepted

## Context
Step T2 reserves a departure slot at the origin airport; each airport has a number of slots per
hour. The commands of the Saga reach any replica of airports-routes (one shared queue), and two
Sagas can ask for the last slot of the same hour at the same time.

## Decision
- A reservation is a row `(flight_operation_id, airport, hour, slot_number)` with
  `UNIQUE(airport, hour, slot_number)` and the flight operation as primary key.
- Reserving tries slot numbers 1..N, each insert in its own transaction; a constraint violation
  means "taken" and the next number is tried. The database decides, without locks or counts.
- The flight operation as key makes the step idempotent: a repeated command finds its slot. Release
  (the compensation) is idempotent too.
- Amended on 2026-12-24: a release is kept in `released_flight_operation`, and a reservation of a
  flight operation already released is refused (`ALREADY_RELEASED`) and takes no slot. Without it, a
  copy of `slot.reserve` delivered after the compensation took the slot again (found by
  `deploy/compose/duplicate.py`). Reserve writes its row and then checks for a release; release
  writes its row and then deletes the slot: whichever comes second sees the other.
- Capacity per airport in `airport_slot_capacity`; airports without a row use
  `aisafe.slots.default-per-hour` (2, small on purpose so a Postman scenario can fill an hour).

## Where the slots are stored
The guarantee holds only if all replicas write to the same table.
1. **A PostgreSQL for airports-routes** (as the event store and the Saga state): simplest and
   consistent; one more small pod. **Chosen**, see [ADR 0007](0007-shared-stores.md).
2. **Only one replica answers T2** (RabbitMQ single active consumer): no new database, but after a
   failover the new replica does not see the slots of the old one.
3. **Route the command to the replica that owns the airport** (the A1 ring): consistent while the
   owner is up; unavailable when it is down.

## Consequences
- At most N inserts per reservation (N is small).
- One row per released flight operation stays in `released_flight_operation`; flight ids are never
  reused, so it only grows with the compensated Sagas.
- A test with 12 concurrent requests for 3 slots proves the capacity is never exceeded.
