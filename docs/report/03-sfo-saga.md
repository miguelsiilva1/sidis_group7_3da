# 3. Orchestrated SFO Saga (`ScheduleFlightUseCase`)

**Authors:** Vasco Magolo, Diogo Nogueira (3.4, and step T3 in 3.1 and 3.3).

The sequence and the state machine are in [section 2](02-architecture.md).

## 3.1 Steps and Transaction Classification

| Step | Service | Type | Action | Compensation |
|---|---|---|---|---|
| **T1** | `flight-ops` | Compensable | Save `ScheduledFlight` in `PENDING` (own transaction, visible immediately) + record `saga_instance` in shared PostgreSQL (`sagas`) | Mark flight `CANCELED` (own transaction) |
| **T2** | `airports-routes` | Compensable | Verify route active, both airports certified for aircraft model, reserve departure slot (`slot.reserve` via AMQP) | Release slot (`slot.release`, idempotent) |
| **T3** | `aircraft-maintenance` | Compensable | Reserve aircraft instance (`flightcopy.record` via AMQP) on the aircraft's stream in the shared `aircraft_event` store, enforcing 37 min turnaround, maintenance windows and **R1** max 4/day UTC ([ADR 0010](../adr/0010-aircraft-reservation-t3.md)) | Send `CANCELED` copy (version + 1, idempotent) |
| **C5** | `airports-routes` | **Pivot** | Confirm that the route still exists and is active, and record the flight copy for the read model / popularity of A2 (`flightcopy.record` via AMQP) | None: once accepted, the Saga only goes forward. Refused or unanswered: T3, T2 and T1 are undone |
| **T4** | `flight-ops` | Retriable | Mark `ScheduledFlight` as `SCHEDULED` (own transaction) + mark `saga_instance` `COMPLETED` | — |

**Pivot:** C5 is the last step that can be refused, so it decides the Saga. Before it is accepted, every step can be undone; after it, only T4 is left, which is local and repeated until it succeeds. If the orchestrator stops between C5 and T4, the recovery sends C5 again (the stored copy answers the same, without a new check) and completes T4.

**Order justification:** T1 creates the semantic lock (`PENDING`) first so concurrent requests immediately see an in-flight operation for the same aircraft. T2 runs before T3 because route/airport certification and hourly slot capacity are cheaper local checks in `airports-routes` and avoid reserving a scarce aircraft when no departure slot exists. T4 executes last as a local retriable update once all external reservations succeed.

## 3.2 Per-Step Transactions, Lost Replies and Restart Recovery

- `ScheduleFlightUseCase.execute(...)` uses `@Transactional(propagation = Propagation.NOT_SUPPORTED)` so no outer database transaction spans AMQP calls. Each local step (T1 `PENDING`, T4 `SCHEDULED`, T1 compensation `CANCELED`) commits in its own `REQUIRES_NEW` transaction, making `PENDING` immediately visible to other queries and preventing silent rollbacks.
- **Lost T2/T3 replies:** before sending T2 or T3 over RabbitMQ, the orchestrator persists intent (`markSlotPending` / `markAircraftPending`) in the shared `saga_instance` table (`sagas` PostgreSQL, [ADR 0007](../adr/0007-shared-stores.md)). If the reply times out (`FleetUnavailableException`), the orchestrator compensates idempotently (`releaseSlot` for T2; `CANCELED` copy + `releaseSlot` for T3).
- **Restart recovery (`SagaRecoveryService`):** every replica periodically claims stale `IN_PROGRESS` / `COMPENSATING` Sagas using optimistic locking (`version` column). If T2 and T3 already succeeded (`IN_PROGRESS` at `T3_AIRCRAFT_RESERVED` with `PENDING` flight), it **resumes forward** (C5 + T4); otherwise it **compensates in reverse order** (T3 → T2 → T1), persisting progress after each step. If a T2 or T3 compensation fails (for instance while a participant is unreachable), the Saga remains `COMPENSATING` so recovery retries it until confirmed.

## 3.3 Isolation Countermeasures and Known Limits

Because Sagas do **not** provide ACID isolation across distributed services, three countermeasures are implemented:

1. **Semantic lock (`PENDING` state):** T1 commits the flight immediately as `PENDING` (non-canceled), so overlapping requests on the same replica (or already replicated) see the reservation in progress.
2. **Per-aircraft guard + active Saga overlap check:** T1 checks both `flightsAcrossReplicas` (via `ReadModelFlights.hasOverlappingFlight`, filtering rows by aircraft in `ReadModelStore` without double-parsing unrelated flights) and active `saga_instance` rows (`IN_PROGRESS` / `COMPENSATING`) inside a JVM-local per-aircraft lock (`synchronized`) before committing `PENDING`.
3. **Database uniqueness & optimistic concurrency:** `uk_flight_aircraft_departure` in `flight-ops` (prevents two flights with the exact same aircraft and start timestamp on the same database), `UNIQUE(airport_code, slot_hour, slot_number)` in `airports-routes` (`departure_slots`), and `version` optimistic locking on `saga_instance`.

**Multi-replica isolation guarantee (T3 + `flight-ops` save guard):** in `flight-ops`, the `synchronized` lock in `ScheduleFlightUseCase` is per JVM and `uk_flight_aircraft_departure` only prevents identical start timestamps on one H2 database, so two overlapping requests hitting different replicas can both pass T1 (and `ScheduledFlightJpaRepository.save` now refuses to overwrite an active flight when inserting a new one or applying another canceled flight). The **authoritative cross-replica guarantee** lives in **T3** (`aircraft-maintenance`, [ADR 0010](../adr/0010-aircraft-reservation-t3.md)): reservations are appended to the aircraft's event stream in the shared PostgreSQL store (`aircraft_event`) with **expected-version optimistic concurrency** (re-reading and re-checking up to 10 times on conflict), enforcing the 37 min turnaround, maintenance windows and **R1** (max 4 departures per UTC day) so two overlapping Sagas on any replicas never both reserve the aircraft (4th countermeasure: a version check, see [section 5](05-event-sourcing.md)).

Unit test proof (single-replica concurrency): `ScheduleFlightSagaP3Test.twoConcurrentOverlappingSagasNeverBothSucceed` runs two concurrent overlapping requests against the **same** `ScheduleFlightUseCase` instance and verifies one succeeds and the other is rejected (`409`). Across replicas: `AircraftEventSourcingIntegrationTest.ensureOverlappingFlightsAskingAtOnceAreNeverBothReserved` sends 6 overlapping T3 commands at once to the shared store, and exactly one is reserved. The T3 rules are covered by `RecordFlightCopyUseCaseTest`, and the expected-version append by `JdbcAircraftEventStoreContract`.

## 3.4 Idempotency Under Duplicate Delivery (WP1 d)

- **T2 (`slot.reserve` / `slot.release`):** `ReserveDepartureSlotUseCase` looks up `flightOperationId` before allocating a slot; a duplicate `slot.reserve` returns the already-held slot without consuming another (`DepartureSlotUseCasesTest.ensureRepeatedRequestAnswersWithTheSameSlot`). `ReleaseDepartureSlotUseCase` returns `RELEASED` even when the slot is already freed (`ensureReleaseOfASlotNotHeldStillAnswersReleased`). The release is kept (`released_flight_operation`, [ADR 0002](../adr/0002-departure-slot-capacity.md)), so a copy of `slot.reserve` delivered after the compensation is refused (`ALREADY_RELEASED`) and takes no slot (`ensureReservationRepeatedAfterTheReleaseTakesNoSlot`); a reservation and its release at the same moment never leave the slot held (`SlotStoreContract.ensureAReservationAndItsReleaseAtTheSameMomentNeverLeaveTheSlotHeld`, on H2 and PostgreSQL).
- **T3 (`flightcopy.record` to `aircraft-maintenance`):** the decision is kept per flight in the aircraft's stream; a repeated reservation, refusal or release answers the same and appends nothing (`RecordFlightCopyUseCaseTest.ensureARepeatedReservationChangesNothing` and the two after it). In experiment 1 ([6.2](06-resilience.md)) a T3 was decided twice, without a new event.
- **C5 (`flightcopy.record` to `airports-routes`):** carries the flight's `version` so older/duplicate copies do not overwrite newer state (compensations send `version + 1`).

**Live demonstration** (author: Diogo Nogueira). `deploy/compose/duplicate.py` binds a queue of its own to the commands exchange while two Sagas run for one aircraft: A, confirmed, and B, 20 minutes after A lands, refused in T3 by the 37 min turnaround, so T2 is compensated. Every command the two Sagas sent (T2 `slot.reserve` and `slot.release`, T3 and C5 `flightcopy.record`) is then published twice more exactly as flight-ops sent it (same body and headers, as the RabbitMQ user `flight-ops` over mutual TLS), and the state is read after each one: the aircraft's events, the departure slots and the flights' v3 status.

- The first run ([duplicate-20261224T103608](experiments/duplicate-20261224T103608/summary.md)) refuted idempotency of T2: the copy of `slot.reserve` of the aborted flight took slot 1 again after its release, because the release deleted the only record of the flight. The T3 and C5 copies changed nothing.
- With the release kept, the second run ([duplicate-20261224T104448](experiments/duplicate-20261224T104448/summary.md)) changed nothing: each copy got the same answer both times (the T2 copy of the aborted flight `REJECTED`, `ALREADY_RELEASED`; the T3 copy of it 409 with the turnaround reason), the aircraft's stream stayed at 6 events, the slot store at 1 row, and the flights `CONFIRMED` and `ABORTED`.
- A copy older than 5 s is not delivered at all: every command expires in its queue after the time its sender waits (`aisafe.commands.timeout-ms`).
- It runs in compose only: the runner publishes as `flight-ops` from the laptop, and the k3s cluster does not publish the broker's AMQP port outside its node. The handlers and their idempotency are the same images in both environments.
