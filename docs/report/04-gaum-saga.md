# 4. Choreographed GAUM Saga (designed, not implemented)

**Authors:** Vasco Magolo (first draft), Diogo Nogueira.

*Ground Aircraft for Unscheduled Maintenance*: when an unscheduled maintenance record is created for an
aircraft, the aircraft becomes `GROUNDED`, every future flight operation assigned to it is cancelled
(not reassigned), and the departure slots of those flights are released. There is no coordinator: each
service reacts to the events of the others. The design reuses the channels that exist today: each
service's topic exchange (`<service>.events`), filled from its outbox or, for the aircraft, from its
event store, and a durable queue per consumer with retries and a dead-letter queue ([section 6.1](06-resilience.md)).

## 4.1 Events, Publishers and Consumers

| Event (routing key) | Publisher | Consumers | Content |
|---|---|---|---|
| `AircraftGrounded` (`aircraft.grounded`) | `aircraft-maintenance`, from the aircraft's event stream | `flight-ops` | registration, maintenance record id (the GAUM id), grounded from, expected end |
| `FlightOperationCanceled` (`flight.canceled`) | `flight-ops`, from its outbox, one per flight | `airports-routes`, `aircraft-maintenance` | flight id, aircraft, departure, reason `AIRCRAFT_GROUNDED`, GAUM id |
| `DepartureSlotReleased` (`slot.released`) | `airports-routes` | none needed; it closes the flow in the logs and metrics | flight id, airport, hour, GAUM id |
| `AircraftReturnedToService` (`aircraft.returned`) | `aircraft-maintenance`, from the stream | `flight-ops` (stops treating the aircraft as grounded) | registration, maintenance record id |

The GAUM id (the maintenance record id) travels in every event and goes into the logs as the Saga id,
beside the trace id.

## 4.2 Local Transactions and Compensations

| Service | On | Local transaction | Compensation |
|---|---|---|---|
| `aircraft-maintenance` | `POST /api/maintenance/records` of a new type `UNSCHEDULED` (`MAINTENANCE_ENGINEER`) | store the record, and append `MaintenanceWindowSet` and `AircraftGrounded` (status `GROUNDED`, a new value beside `UNDER_MAINTENANCE`) to the aircraft's stream in one append, with the expected version | when the record is cancelled or completed: append `AircraftReturnedToService` |
| `flight-ops` | `AircraftGrounded` | in one transaction, mark `CANCELED` every flight of the aircraft that departs after the grounding and is `PENDING` or `SCHEDULED`, and write one `FlightOperationCanceled` per flight to the outbox | none: a cancelled flight stays cancelled when the aircraft returns (reassignment is not required); a new SFO Saga books it again |
| `airports-routes` | `FlightOperationCanceled` | release the flight's departure slot (`ReleaseDepartureSlotUseCase`, already idempotent) and publish `DepartureSlotReleased` | none: releasing is the compensation of T2 |
| `aircraft-maintenance` | `FlightOperationCanceled` | append `AircraftReleased` for the flight (the step T3 compensation, already idempotent) | none |

**Pivot and recovery.** The pivot is the append of `AircraftGrounded`: once it is in the stream, the
aircraft is grounded and every later step must happen. Those steps can only be retried, never refused
by a business rule (cancelling a future flight and releasing a slot cannot fail on the rules), so the
Saga recovers forward: a consumer that fails retries 3 times, then the message waits in its dead-letter
queue until it is reprocessed. A flight that has already departed (`IN_FLIGHT`, `COMPLETED`) is not
cancelled. The only compensation is `AircraftReturnedToService`, when the unscheduled record turns out
not to be needed.

**Idempotency.** `flight-ops` cancels only flights not yet cancelled, so a repeated `AircraftGrounded`
cancels nothing new and publishes nothing. A repeated `FlightOperationCanceled` finds the slot already
free and the aircraft already released, as a repeated compensation of the SFO Saga does today.

**Against SFO Sagas running at the same time.** An SFO Saga that reaches T3 after the grounding is
refused there: the aircraft is grounded, and the window overlaps the record. A Saga that
passed T3 just before the grounding still has its flight `PENDING`, which `flight-ops` cancels with the
others. Its T4 must therefore change the flight to `SCHEDULED` only while it is still `PENDING` (a
conditional update on the semantic lock of T1); if GAUM cancelled it first, T4 finds `CANCELED` and
the Saga compensates T3 and T2, which are idempotent, so nothing is released twice.

## 4.3 Sequence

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

## 4.4 Orchestration (SFO) against Choreography (GAUM)

| | SFO, orchestrated | GAUM, choreographed |
|---|---|---|
| Who waits | the planner, for 201, 409 or 503 | nobody: the engineer gets 201 when the aircraft is grounded |
| Steps | a strict order (T1, T2, T3, T4), and a refusal in any step undoes the earlier ones | one fact, then independent reactions in parallel (slots, aircraft) |
| Refusals by a rule | at T2 and T3, so compensations are conditional and ordered | none after the pivot; failures are only retried |
| State of the Saga | one row in `saga_instance`, which a replica resumes or compensates after a restart | no single row: each service's state, and the queues and dead-letter queues between them |
| Coupling | `flight-ops` knows every participant and its commands | `aircraft-maintenance` knows no consumer; a new reaction (warning the crew) is a new consumer, with no change to the publisher |
| Debugging | the Saga's state and one trace | the GAUM id across the logs of three services |

SFO is orchestrated because a user waits for one answer, the order matters, and a refusal at T2 or T3
must undo the earlier steps in the reverse order, which a single owner of the Saga's state does
reliably, including after a restart. GAUM is choreographed because grounding is a fact that cannot be
refused once recorded, its reactions are independent of each other and can only be retried, and no one
waits for them to finish. A coordinator would add a component to keep available and a dependency of
`aircraft-maintenance` on every consumer, for no decision to take.
