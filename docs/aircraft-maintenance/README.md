# aircraft-maintenance

The Aircraft & Maintenance service of AISafe: aircraft models and aircraft, their operational
status, and maintenance records, templates and parts. It runs as three replicas, each with its own
database, that answer for each other.

|                      |                                                                                                                    |
| -------------------- | ------------------------------------------------------------------------------------------------------------------ |
| Code                 | [`aircraft-maintenance/`](../../aircraft-maintenance) (packages `aircrafts`, `maintenance`, `flightcopies`)        |
| Port                 | 8081 (each replica)                                                                                                |
| Entry                | virtual IP of the service (`VIP_AIRCRAFT_MAINTENANCE` in `deploy/config.sh`), through the Envoy entry of each node |
| One replica directly | node ports 30810, 30811, 30812 (`aircraft-maintenance-0..2`), on any node                                          |
| API documentation    | `/swagger-ui.html` and `/v3/api-docs` of any replica                                                               |
| Depends on           | nothing: the end of the dependencies                                                                               |
| Used by              | airports-routes (C1, C3), flight-ops (C1, C4)                                                                      |

## 1. Logical view

![Logical view](svg/logical-view.svg)

The three instances are equal: the client reaches any of them through the entry, and each one
forwards to its peers what it cannot answer. It calls no other service, so it can run, and be
tested, alone.

## 2. Components (C4 level 3)

![Components](svg/components.svg)

Each replica keeps the three layers of the monolith (`domain`, `application`, `infrastructure`),
checked by `ArchitectureTest`. What the distribution added:

| Component                                                                                       | What it does                                                                       |
| ----------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------- |
| `AircraftInternalController`, `AircraftModelInternalController`                                 | Aircraft and model data for other services (C1, C3), wherever the aircraft is held |
| `FlightCopyController`, `RecordFlightCopyUseCase`                                               | Receives the copies of the flights from flight-ops (C4): reserves the aircraft     |
| `AircraftAcrossReplicas`, `MaintenanceRecordsAcrossReplicas`, `FlightCopiesAcrossReplicas`      | Every record of all replicas, for listings, reports and checks                     |
| `*ReplicaHandler` (`*/infrastructure/replication`)                                              | What is copied to other replicas, and how a received copy is applied               |
| `PeerForwardingAdvice`, `PeerClient`, `ReplicaGatherer`, `Replicator`, `ReplicaSync` (`common`) | Forwarding and replication shared by every service                                 |
| `JdbcAircraftEventStore` (`aircrafts/infrastructure/eventstore`) | The events and snapshots of each aircraft, in the PostgreSQL shared by the replicas ([ADR 0009](../adr/0009-aircraft-event-sourcing.md), Assignment 3) |
| `AircraftTableProjection`, `AircraftEventPublication` | From the event store: the aircraft table of each replica, and the `aircraft.*` messages |
| `FlightCopyCommandHandler`, `RecordFlightCopyUseCase` | C4 over RabbitMQ: step T3 of the SFO Saga and its compensation ([ADR 0010](../adr/0010-aircraft-reservation-t3.md)) |
| `MaintenanceWindowRecorder` | Planned maintenance as events of the aircraft, so that T3 sees it |

The diagram shows the service as it runs now, with events on. The `Gathered*` classes, which ask the
peers over HTTP, are used only when events are off.

## 3. Domain model

![Domain model](svg/domain-model.svg)

## 4. Where the data lives

| Data                                                      | Kept by                                                                 | Why                                                                         |
| --------------------------------------------------------- | ----------------------------------------------------------------------- | --------------------------------------------------------------------------- |
| Aircraft models, maintenance templates, maintenance parts | **every replica** (catalog)                                             | Few, rarely change, and needed to register aircraft and maintenance records |
| Aircraft                                                  | the **event store** (PostgreSQL) shared by the replicas; each replica keeps a projection of all of them | One place checks the expected version ([ADR 0009](../adr/0009-aircraft-event-sourcing.md)) |
| Maintenance records                                       | the replica that created it (**home**) and the **next one** in the ring | Partitioned data: a replica may not have a record and must ask its peers    |
| Flight copies (from flight-ops)                           | home and next replica                                                   | Same as maintenance records                                                 |

Ring: `aircraft-maintenance-0 → 1 → 2 → 0`. Two copies of every partitioned record: any one replica can
be lost without losing data.

## 5. Contracts it offers

| #   | Caller                      | Request                                | Answer                                                                                                      |
| --- | --------------------------- | -------------------------------------- | ----------------------------------------------------------------------------------------------------------- |
| C1  | airports-routes, flight-ops | `GET /internal/aircrafts/{reg}`        | registration, model, status, seat capacity, range, fuel consumption; 404 if no replica holds it             |
| C3  | airports-routes             | `GET /internal/aircraft-models/{name}` | 200 with the manufacturer if the model exists, 404 if not                                                   |
| C4  | flight-ops                  | `PUT /internal/flights/{id}`           | 200 stored (idempotent); 404 the aircraft does not exist; 409 the aircraft is inactive, under maintenance, or refused by the rules of T3 ([ADR 0010](../adr/0010-aircraft-reservation-t3.md)) |

The table shows the contracts over HTTP, used when events are off: each call carries the token of the
calling service ([ADR 0005](../adr/0005-service-token-or-user-token.md)). With events on, as deployed,
the same contracts go through RabbitMQ (section 11). Through the virtual IP, `/internal/**` answers 404: only services inside the
cluster reach it.

## 6. Scenarios

### 6.1 C4 copy of a flight: the "reserve the aircraft" step of the scheduling Saga

![C4](svg/sd_c4_reserve_aircraft.svg)

A 404 or 409 makes flight-ops cancel the flight. When a later step fails, flight-ops sends a newer
copy with status CANCELED (the compensation), which frees the aircraft. The whole Saga is in the
[system documentation](../README.md#102-scheduling-a-flight-saga).

### 6.2 GET forwarded to the peers

Same mechanism as every service: [system documentation, section 7](../README.md#7-replication-and-forwarding-peer-to-peer).

## 7. Listings and reports over every replica

Records are partitioned, so the use cases that need **all** of them read every replica
(`ReplicaGatherer`), keep one entry per key (the newest version) and only then sort and page.

| Reads every replica | Use cases                                                                                                                                                                                                       |
| ------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| aircraft            | list and search aircraft, fleet status, utilization and operational hours, top utilized models, maintenance due, maintenance costs by aircraft or model, average turnaround, delete an aircraft model (in use?) |
| maintenance records | search and list records, ongoing maintenance, total maintenance hours, maintenance due, costs, turnaround, create a record, delete an aircraft, a part or a template (in use?)                                  |
| flight copies       | utilization, operational hours, top utilized models, maintenance due, delete an aircraft (has flights?)                                                                                                         |

`X-Unreachable-Peers` lists the replicas that did not answer; `X-Partial-Result: true` is added only
when data may be missing (both holders of some records did not answer).

## 8. Failures

| Failure                              | Behaviour                                                                                          |
| ------------------------------------ | -------------------------------------------------------------------------------------------------- |
| One replica down                     | Its records are served by the next replica; listings complete; the entry stops sending it requests |
| Replica restarts (disk kept)         | Asks its peers for what changed before reporting ready                                             |
| Replica reborn empty on another node | Recovers the catalogs and its records from the peers before reporting ready                        |
| Other services down                  | Nothing here depends on them                                                                       |
| Event store (PostgreSQL) down        | No aircraft can change; in k3s the replicas leave the entry, which answers 503 (ADR 0009)          |

## 9. Security

- Every request needs a JWT issued by Keycloak, validated here without calling it.
- Access by role (`SecurityConfig`), the rules of the monolith plus the roles of Assignment 3. Every
  endpoint is in the [access-control matrix](../security.md).
- `/internal/replicas/**` (replication between replicas): only the token of aircraft-maintenance itself.
- `/internal/**` (C1, C3, C4): only the token of a service, never a user's; C4 only from flight-ops. Not
  reachable through the virtual IP (404 at the entry).
- Connections between services and replicas use mutual TLS, and RabbitMQ accepts only TLS
  ([ADR 0006](../adr/0006-mutual-tls.md)).
- Every log line carries the replica and the correlation id.

## 10. Known limitations

Those of the whole system: [system documentation, section 13](../README.md#13-known-limitations).

## 11. Assignment 2: events and read model

With `EVENTS_ENABLED=true` (both deployments, compose and k3s); the whole picture is in
[`../assignment-2.md`](../assignment-2.md).

| Routing key (`aircraft-maintenance.events`) | `data`                                                                                    | Read by                                                 |
| ------------------------------------------- | ----------------------------------------------------------------------------------------- | ------------------------------------------------------- |
| `aircraft.created/updated/deleted`          | the aircraft as replicated: registration, status, manufacturing date, model, seats, range | every replica's read model; airports-routes; flight-ops |
| `aircraftmodel.created/updated/deleted`     | the model without its image bytes (`AircraftModelView`, with `hasImage`)                  | every replica's read model; airports-routes; flight-ops |
| `maintenancerecord.created/updated/deleted` | the record as replicated                                                                  | every replica's read model                              |
| `flightcopy.created/updated/deleted`        | the copy of the flight (C4)                                                               | every replica's read model                              |

- **Read side (CQRS):** `ReadModelAircraft`, `ReadModelMaintenanceRecords` and
  `ReadModelFlightCopies` answer the listings and reports of section 7 from the replica's read model
  (with the aircraft and records of every replica) instead of asking the peers. The use cases did not
  change. The details of one aircraft still come from the write model. The aircraft listing says
  which side answered in `X-Query-Side` (`read-model`, or `peers` without events).
- **Commands and queries it answers** (queue `aircraft-maintenance.commands`, any replica):
  `flightcopy.record` (C4, `FlightCopyCommandHandler`, the same use case as the HTTP route),
  `aircraft.get` and `aircraftmodel.get` (C1 and C3 for a copy that does not have the key yet,
  `FleetQueryHandlers`), and `snapshot` (every aircraft or model of the read model, for a replica of
  another service filling its copy).
