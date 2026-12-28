# flight-ops

The Flight Operations service of AISafe: scheduling flights (assigning an aircraft to a route),
checking that the aircraft is available, and utilization reports. It runs as three replicas, each
with its own database, that answer for each other.

|                      |                                                                                                          |
| -------------------- | -------------------------------------------------------------------------------------------------------- |
| Code                 | [`flight-ops/`](../../flight-ops) (packages `flights`, `fleet`, `flightops`)                             |
| Port                 | 8083 (each replica)                                                                                      |
| Entry                | virtual IP of the service (`VIP_FLIGHT_OPS` in `deploy/config.sh`), through the Envoy entry of each node |
| One replica directly | node ports 30830, 30831, 30832 (`flight-ops-0..2`), on any node                                          |
| API documentation    | `/swagger-ui.html` and `/v3/api-docs` of any replica                                                     |
| Depends on           | airports-routes (C2, C5), aircraft-maintenance (C1, C4)                                                  |
| Used by              | nobody: the start of the dependencies                                                                    |

## 1. Logical view

![Logical view](svg/logical-view.svg)

The three instances are equal: the client reaches any of them through the entry, and each one
forwards to its peers what it cannot answer. Calls to the other services go to the Envoy entry of
the same node, which picks a ready replica and repeats the request on another one if it fails.

## 2. Components (C4 level 3)

![Components](svg/components.svg)

| Component                                                                                       | What it does                                                                                                                                                                               |
| ----------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `ScheduleFlightUseCase`                                                                         | The scheduling Saga (section 6.1)                                                                                                                                                          |
| `Fleet` / `HttpFleet` (`fleet`)                                                                 | Port to the other services (C1, C2, C4, C5). Sends the service's token and the correlation id; 503 when a service does not answer |
| `SagaCompensationService` (`flightops/infrastructure/saga`)                                     | Compensations that could not be delivered: stored in the database, retried every 5 s                                                                                                       |
| `FlightsAcrossReplicas` (`GatheredFlights`)                                                     | Every flight of all replicas: overlapping flights of an aircraft, reports                                                                                                                  |
| `FlightReplicaHandler`                                                                          | What is copied to the next replica, and how a received copy is applied                                                                                                                     |
| `PeerForwardingAdvice`, `PeerClient`, `ReplicaGatherer`, `Replicator`, `ReplicaSync` (`common`) | Forwarding and replication shared by every service                                                                                                                                         |
| `SagaStateService`, `SagaRecoveryService` (`flightops/infrastructure/saga`) | State of each SFO Saga in the PostgreSQL shared by the replicas; a Saga stopped for 30 s is resumed or compensated by any of them (Assignment 3) |
| `MessagingSlotReservation`, `MessagingFleet` (`fleet/infrastructure/messaging`) | Steps T2 and T3, C5 and their compensations over RabbitMQ; routes and aircraft from the read model |
| `AirportsRoutesResilience`, `StaleDataHeaderFilter` (`fleet/infrastructure/resilience`) | Retry, timeout, circuit breaker and bulkhead of the calls to airports-routes; what is answered with the circuit open |

The diagram shows the service as it runs now, with events on. `HttpFleet` and `GatheredFlights`, which
ask over HTTP, are used only when events are off.

## 3. Domain model

![Domain model](svg/domain-model.svg)

Routes and aircraft belong to other services: with events on, each replica reads them from a copy kept
by the events (section 11); without events, it asks their owners at each scheduling (C2, C1). The service keeps its own `IataCode` and
`RegistrationNumber` instead of sharing them with the other services.

## 4. Where the data lives

| Data                  | Kept by                                                                 | Why                                                                      |
| --------------------- | ----------------------------------------------------------------------- | ------------------------------------------------------------------------ |
| Scheduled flights     | the replica that created it (**home**) and the **next one** in the ring | Partitioned data: a replica may not have a flight and must ask its peers |
| Pending compensations | the replica that could not deliver them                                 | Retried by that replica only                                             |

Ring: `flight-ops-0 → 1 → 2 → 0`.

A flight's `id` is the same on every replica that holds it, and in its copies (C4, C5). Each replica
gives the ids that end in its own digit (`flight-ops-0`: 1, 11, 21…; `flight-ops-1`: 2, 12, 22…),
after the highest one it holds, so no two replicas give the same id without having to agree on
it. A replica reborn empty recovers its flights before it is ready, and goes on after them. The
database's own row number (domain identity apart from database identity, as in PSOFT) never
leaves the replica.

## 5. Contracts it uses

| #   | Owner                | Request                         | Used for                                                          |
| --- | -------------------- | ------------------------------- | ----------------------------------------------------------------- |
| C2  | airports-routes      | `GET /internal/routes/{o}/{d}`  | the route exists, is active; minimum capacity and range; distance |
| C1  | aircraft-maintenance | `GET /internal/aircrafts/{reg}` | the aircraft exists, its status, seats and range                  |
| C4  | aircraft-maintenance | `PUT /internal/flights/{id}`    | reserve the aircraft (copy SCHEDULED) or free it (copy CANCELED)  |
| C5  | airports-routes      | `PUT /internal/flights/{id}`    | confirm the route (copy SCHEDULED)                                |

The table shows the contracts over HTTP, used when events are off. With events on, as deployed, they go
through RabbitMQ (section 11), and so do `slot.reserve` and `slot.release`, step T2 of the SFO Saga.

Each copy carries the flight's version: C4 and C5 are idempotent, so a step can be repeated.

## 6. Scenarios

### 6.1 Scheduling a flight (Saga)

![Saga](../svg/sd_schedule_flight_saga.svg)

The diagram shows the Saga of Assignment 1, over HTTP. The table shows the SFO Saga as it runs now
([report, section 3](../report/03-sfo-saga.md)):

| Step   | Local transaction                                                                                       | If it fails                                                 |
| ------ | ------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------- |
| Before | Route exists and is active; aircraft exists, available and compatible                                   | 404 / 409 / 400, nothing to undo                            |
| T1     | No overlapping flight or Saga of the aircraft; flight saved PENDING                                     | 409, nothing to undo                                        |
| T2     | airports-routes reserves the departure slot (`slot.reserve`)                                            | flight CANCELED; 409 / 503                                  |
| T3     | aircraft-maintenance reserves the aircraft (`flightcopy.record`)                                        | slot released, flight CANCELED; 409 / 503                   |
| C5     | airports-routes stores the copy of the flight                                                           | aircraft and slot released, flight CANCELED; 409 / 503      |
| T4     | flight SCHEDULED                                                                                        | retried by the recovery                                     |

With no answer from T2 or T3 (503), the step itself is also undone: its result is unknown.

### 6.2 A compensation that cannot be delivered

![Compensation](svg/sd_compensation_retry.svg)

## 7. Listings and reports over every replica

| Use case                                                  | Reads every replica |
| --------------------------------------------------------- | ------------------- |
| Scheduled flights of an aircraft                          | flights             |
| Scheduling a flight (overlapping flights of the aircraft) | flights             |
| Utilization report                                        | flights             |

## 8. Failures

| Failure                                      | Behaviour                                                                                          |
| -------------------------------------------- | -------------------------------------------------------------------------------------------------- |
| One replica down                             | Its flights are served by the next replica; listings complete; the entry stops sending it requests |
| Replica restarts or is reborn empty          | Recovers its flights from the peers before reporting ready                                         |
| airports-routes or aircraft-maintenance down | Scheduling answers 503 (`Retry-After`) and undoes what was done; listings and reports keep working |
| A compensation cannot be delivered           | Stored and retried every 5 s until delivered                                                       |

## 9. Security

- Every request needs a JWT issued by Keycloak, validated here without calling it.
- Access by role (`SecurityConfig`): scheduling a flight requires FLIGHT_PLANNER or ATCC; importing
  flights requires BACKOFFICE_OPERATOR; AUDITOR can only read. Every endpoint is in the
  [access-control matrix](../security.md).
- Calls to the other services over HTTP carry the service's own token (role `SERVICE`), never the user's
  ([ADR 0005](../adr/0005-service-token-or-user-token.md)). Connections use mutual TLS, and RabbitMQ
  accepts only TLS ([ADR 0006](../adr/0006-mutual-tls.md)).
- `/internal/replicas/**` (replication between replicas): only the token of flight-ops itself.

## 10. Known limitations

- **No two-phase commit:** between T3 and T4 the aircraft is reserved for a flight that may still
  be canceled (a Saga is eventually consistent).
- **Overlap check across replicas is best effort:** two flights for the same aircraft scheduled at
  the same time on two replicas can both pass T1; T3 refuses the second, which is compensated.
- The rest, as for the whole system: [system documentation, section 13](../README.md#13-known-limitations).

## 11. Assignment 2: messaging, the Saga over RabbitMQ and CQRS

With `EVENTS_ENABLED=true` (both deployments, compose and k3s), `Fleet` is `MessagingFleet` and `FlightsAcrossReplicas` is `ReadModelFlights`; the whole picture is in
[`../assignment-2.md`](../assignment-2.md).

- **Queries (C1, C2, C3):** the aircraft, aircraft models and routes come from this replica's read
  model, kept by the events of aircraft-maintenance and airports-routes and by a snapshot asked on
  startup. A key not there yet (an aircraft created a moment ago) is asked to its owner over the
  broker (`aircraft.get`, `route.get`): never a false 404.
- **Commands (C4, C5):** the Saga's steps go through the broker as the command `flightcopy.record`
  (request/reply, expiring in 5 s), checked by the owner at that moment. The answers become the same
  exceptions as over HTTP, so `ScheduleFlightUseCase` and the compensations did not change: the Saga
  is still orchestrated here ([diagram](../svg/sd_schedule_flight_saga_amqp.svg)).
- **CQRS read model and events (`flight.*`):** scheduled flights are published to RabbitMQ
  (`flight.created`, `flight.updated`, `flight.deleted`) via the transactional outbox (`event_outbox`
  and `EventRelay`). Each replica maintains its own read model via `FlightProjection` and
  `ReadModelListener`. Queries (`FlightsAcrossReplicas`) are answered by `ReadModelFlights` directly from
  the local `read_model` table, so listings, overlap checks during scheduling, and utilization reports no
  longer need to gather from peers over HTTP. `ReadModelReconciler` automatically reconciles flights on
  startup and periodically.
