# 4. Choreographed GAUM Saga (designed, not implemented)

**Authors:** Vasco Magolo (first draft), Diogo Nogueira.

*Ground Aircraft for Unscheduled Maintenance*: an unscheduled maintenance record grounds the aircraft,
cancels its future flights (not reassigned) and releases their departure slots. There is no
coordinator; each service reacts to the others' events over the channels that exist today (each
service's `<service>.events` exchange, a durable queue per consumer, retries and a dead-letter queue).

## 4.1 Events, Publishers and Consumers

| Event (routing key) | Publisher | Consumers | Content |
|---|---|---|---|
| `AircraftGrounded` (`aircraft.grounded`) | `aircraft-maintenance`, from the aircraft's event stream | `flight-ops` | registration, maintenance record id (the GAUM id), grounded from, expected end |
| `FlightOperationCanceled` (`flight.canceled`) | `flight-ops`, from its outbox, one per flight | `airports-routes`, `aircraft-maintenance` | flight id, aircraft, departure, reason `AIRCRAFT_GROUNDED`, GAUM id |
| `DepartureSlotReleased` (`slot.released`) | `airports-routes` | none; it closes the flow in the logs | flight id, airport, hour, GAUM id |
| `AircraftReturnedToService` (`aircraft.returned`) | `aircraft-maintenance`, from the stream | `flight-ops` (stops treating the aircraft as grounded) | registration, maintenance record id |

The GAUM id travels in every event and is logged as the Saga id.

## 4.2 Local Transactions and Compensations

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
| Who waits | the planner, for 201, 409 or 503 | nobody after the grounding |
| Steps | strict order, a refusal at T2 or T3 undoes the earlier ones | one fact, then independent reactions |
| State | one `saga_instance` row, resumed after a restart | the services' state and the queues between them |
| Coupling | `flight-ops` knows every participant | the publisher knows no consumer |

SFO is orchestrated because a user waits for one answer and a refusal must undo the earlier steps in
reverse order, which one owner of the Saga's state does reliably, even after a restart. GAUM is
choreographed because grounding cannot be refused once recorded, its reactions are independent and only
retried, and nobody waits for them: a coordinator would be one more component to keep available, with no
decision to take.
