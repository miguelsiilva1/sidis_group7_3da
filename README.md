# AISafe

A distributed RESTful backend for aviation safety management - aircraft, airports, flight routes, maintenance records and scheduled flights - split into services that run replicated on a k3s cluster.

## About

AISafe is designed to manage the operational data of an airline organisation. It provides a structured API that any frontend (web or mobile) can consume to:

- Register and track **aircraft models** and individual **aircraft** instances across their full lifecycle
- Manage **airport** information including runways, facilities, certifications, and operational status
- Define and maintain **flight routes** between airports, including history of changes
- Schedule and record **maintenance** operations with templates, parts inventory, and technician notes
- **Schedule flights**, assigning an available aircraft to a route

The system is distributed (SIDIS): the original monolith is split into **three services**, each running as **three replicas** with their own database. A replica that does not hold the requested data asks its peers (peer-to-peer forwarding and aggregation), every write is copied to other replicas (eventual consistency), and the system keeps answering with a replica or a whole machine down.

The system is built around **role-based access control** with eight roles:

| Role                   | Description                                                           |
| ---------------------- | --------------------------------------------------------------------- |
| Admin                  | Full system access                                                    |
| Backoffice Operator    | Airport and aircraft management                                       |
| ATCC                   | Air Traffic Control - route and airport visibility, flight scheduling |
| Maintenance Technician | Record maintenance operations                                         |
| Maintenance Supervisor | Manage parts, templates, and maintenance oversight                    |
| Flight Planner         | Schedules flights; can do what ATCC does (Assignment 3)               |
| Maintenance Engineer   | Can do what the technician and the supervisor do (Assignment 3)       |
| Auditor                | Only reads, including the event history of each aircraft (Assignment 3) |

All endpoints are authenticated via **JWT** (issued by Keycloak, checked by each service) and return **HAL-compliant** responses (HATEOAS) with links to related resources.

## Assignment 3

What Assignment 3 added. The technical report, one file per section, starts at [`docs/report/README.md`](docs/report/README.md).

| Topic | What exists | Where |
| ----- | ----------- | ----- |
| Distributed transactions | Orchestrated Saga to schedule a flight, with compensation and recovery; a second Saga designed as choreography | [SFO](docs/report/03-sfo-saga.md), [GAUM](docs/report/04-gaum-saga.md) |
| Event Sourcing | Each aircraft is the replay of its events, with snapshots and questions about the past | [section 5](docs/report/05-event-sourcing.md) |
| Resilience | Timeout, retry, circuit breaker, bulkhead and fallback; two failure experiments | [section 6](docs/report/06-resilience.md) |
| Observability | Prometheus, Grafana, Loki and Jaeger, with three alerts and one trace per Saga | [section 7](docs/report/07-observability.md) |
| Security | Keycloak (OAuth2), service tokens, mutual TLS, access-control matrix | [section 8](docs/report/08-security.md) |
| Deployment | CI/CD, Pact contracts, Blue-Green with rollback, API v3 with v2 deprecated | [section 9](docs/report/09-deployment-and-governance.md) |
| Decisions | Ten ADRs | [`docs/adr/`](docs/adr/README.md) |

## Tech Stack

| Layer          | Technology                                                       |
| -------------- | ---------------------------------------------------------------- |
| Language       | Java 25                                                          |
| Framework      | Spring Boot 4                                                    |
| Persistence    | Spring Data JPA + Hibernate + H2 (one file per replica) + Flyway; one PostgreSQL per service for what its replicas share |
| Security       | Spring Security + JWT (Keycloak), HTTPS at the entry, mutual TLS between services, audit trail |
| Messaging      | RabbitMQ over TLS (events and the commands of the Saga)          |
| Resilience     | Resilience4j                                                     |
| Observability  | Prometheus, Grafana, Loki, Fluent Bit, Jaeger (OpenTelemetry)    |
| Contract tests | Pact                                                             |
| API style      | REST + HATEOAS (Spring HATEOAS)                                  |
| API docs       | SpringDoc OpenAPI (Swagger UI)                                   |
| Validation     | Jakarta Validation + Hibernate Validator                         |
| Utilities      | Lombok                                                           |
| Build          | Maven (wrapper included - no local install required), Docker images (`Dockerfile`) |
| Infrastructure | Proxmox VMs, k3s, MetalLB (virtual IPs), Envoy (entry), Keycloak, RabbitMQ, PostgreSQL, vigia |

## Architecture

The system is made of three services and a shared library, one Maven module each:

| Module                 | Owns                                                               | Port | Calls                                                   |
| ---------------------- | ------------------------------------------------------------------ | ---- | ------------------------------------------------------- |
| `aircraft-maintenance` | aircraft, aircraft models, maintenance records, templates, parts   | 8081 | -                                                       |
| `airports-routes`      | airports, certifications, routes, route history                    | 8082 | aircraft-maintenance (C1, C3)                           |
| `flight-ops`           | scheduled flights (Saga), utilization reports                      | 8083 | airports-routes (C2, C5), aircraft-maintenance (C1, C4) |
| `common`               | library: forwarding, replication, token validation, tracing, audit | -    | -                                                       |
| `grpc-contracts`       | library: the Protocol Buffers contract of the route queries (C2)   | -    | -                                                       |

Requests flow through the cluster like this:

```
                              Client (REST + JWT)
                                      │
                    virtual IP of the service (MetalLB)
                                      │
                                      ▼
                     entry (Envoy) of the VM that holds the IP
                       sends it to a ready replica, retries on another one
                                      │
          ┌───────────────────────────┼───────────────────────────┐
          ▼                           ▼                           ▼
     replica -0  ◀── peer to peer ──▶ replica -1 ◀── peer to peer ──▶ replica -2
     own database                 own database                own database

  flight-ops ──C2, C5──▶ airports-routes ──C1, C3──▶ aircraft-maintenance
      └───────────────────────C1, C4──────────────────────────▲
```

Inside each service, requests flow through three layers within each bounded context:

```
                         HTTP Request
                               │
                               ▼
┌─────────────────────────────────────────────────────────────┐
│                      infrastructure/                        │
│   Controllers, JPA adapters, replication handlers, filters, │
│   Spring Security config, clients of other services         │
└──────────────────────────────┬──────────────────────────────┘
                               │
                               ▼
┌─────────────────────────────────────────────────────────────┐
│                       application/                          │
│              One Use Case class per user action             │
│   RegisterAirportUseCase, ScheduleFlightUseCase, etc.       │
└──────────────────────────────┬──────────────────────────────┘
                               │
                               ▼
┌─────────────────────────────────────────────────────────────┐
│                         domain/                             │
│         Entities, value objects, repository interfaces      │
│   Airport, Route, Aircraft, ScheduledFlight, etc.           │
└─────────────────────────────────────────────────────────────┘
```

Each bounded context follows this same three-layer structure. Distribution concerns live in `common`:

```
aircraft-maintenance/src/main/java/aisafe/
├── aircrafts/           # Aircraft, AircraftModel, RegistrationNumber; C1 and C3
├── maintenance/         # MaintenanceRecord, MaintenanceTemplate, MaintenancePart
└── flightcopies/        # copies of the flights of flight-ops (C4)
airports-routes/src/main/java/aisafe/
├── airports/            # Airport, Runway, IataCode, certifications
├── routes/              # Route, RouteHistory; C2
├── flightcopies/        # copies of the flights of flight-ops (C5)
└── fleet/               # client of aircraft-maintenance (C1, C3)
flight-ops/src/main/java/aisafe/
├── flights/             # ScheduledFlight, ScheduleFlightUseCase (the Saga)
├── fleet/               # client of airports-routes and aircraft-maintenance (C1, C2, C4, C5)
└── flightops/           # saga compensations, bootstrap, security
common/src/main/java/aisafe/shared/
├── domain/              # DomainException, PaginatedResult, ...
├── application/         # UseCase (base interface + annotations)
└── infrastructure/
    ├── peers/           # PeerClient, PeerForwardingAdvice: forwarding to other replicas
    ├── replication/     # Replicator, outbox, ReplicaSync, ReplicaGatherer
    └── security/        # JWT validation, service tokens, audit trail
```

Full architecture (C4 context and containers, logical and physical views, contracts between services, consistency model, fault tolerance, security, scenarios): [`docs/README.md`](docs/README.md).

## Getting Started

**On one computer** (needs Docker with about 7 GB of memory; not Java): a k3s cluster of one node in a container, with
everything (services, Keycloak, RabbitMQ, PostgreSQL, mutual TLS):

```bash
export CONFIG=deploy/config.laptop.sh
deploy/setup.sh       # from scratch
deploy/test.sh        # TLS checks and Postman collections
deploy/teardown.sh    # deletes it
```

Optional, after `deploy/setup.sh`:

```bash
deploy/setup.sh observability      # Prometheus, Grafana, Loki and Jaeger (about 1 GB more of memory)
deploy/setup.sh autoscaling        # query replicas of airports-routes and their autoscaler (about 400 MB each, 1 to 4)
deploy/blue-green.sh start IMAGE   # a new version of flight-ops beside the old one; then switch, rollback or finish
```

**On a cluster of three nodes** (three VMs on Proxmox, or three existing Debian/Ubuntu machines):

```bash
cp deploy/config.example.sh deploy/config.sh   # machines, network, virtual IPs
deploy/setup.sh                                # VMs, k3s, services, checks (~15 min the first time)
```

Step by step, requirements and troubleshooting: [`deploy/README.md`](deploy/README.md). Once running:

| Resource             | URL                                                         |
| -------------------- | ----------------------------------------------------------- |
| Keycloak (tokens)    | `https://<VIP_LOGIN>/realms/aisafe/protocol/openid-connect/token` |
| A service            | `https://<VIP of the service>/api/...`                      |
| One replica directly | `https://<any node>:<30810-30812, 30820-30822, 30830-30832>`, with the certificate `deploy/pki/out/postman.crt` |
| Swagger UI           | `/swagger-ui.html` of any replica                           |

The virtual IPs answer only with HTTPS. Their certificates are signed by the group's CA, which
`deploy/setup.sh` makes and saves in `deploy/entry.crt`: trust it in the client (`curl --cacert deploy/entry.crt`, Postman:
see [`docs/postman/README.md`](docs/postman/README.md)).

**For development**, the same system in Docker Compose (about 5 GB of memory), which starts faster: `deploy/compose/up.sh`,
`test.sh` and `down.sh` ([docs/postman/README.md](docs/postman/README.md#assignment-3-everything-on-this-computer-with-tls)).

| Resource     | URL                                                  |
| ------------ | ---------------------------------------------------- |
| Swagger UI   | `https://localhost:<10441, 10442, 10443>/swagger-ui.html` |
| OpenAPI spec | `https://localhost:<port>/v3/api-docs`               |

### Users

They are in Keycloak (realm `aisafe`): `admin`, `operator`, `atcc`, `technician` and `supervisor` (roles of Assignments 1 and 2),
`planner`, `engineer` and `auditor` (Assignment 3). Their passwords are random, made on the first start: on a
cluster, `deploy/secret.sh keycloak-realm users-password` (for `admin`, `admin-user-password`); in Docker Compose, in
`deploy/compose/.run/secrets.env`.

Ask Keycloak for a token (`POST /realms/aisafe/protocol/openid-connect/token`), then pass it as `Authorization: Bearer <token>` to any service.

## The system running

The dashboards and the trace of Assignment 3 are in the [report](docs/report/07-observability.md). The screenshots below
are of Assignment 1, on the reference cluster (3 VMs on Proxmox).

**The cluster**: three k3s nodes, one replica of each service per node (and, when they were taken, one login: today Keycloak), an entry
(Envoy) on every node, and the four virtual IPs on port 443.

![Cluster](docs/screenshots/cluster.png)

**The demo dashboard** (`deploy/dashboard/dashboard.sh`): requests travelling from this computer
through a virtual IP and an entry to a replica. Here a list of flights: the flight-ops replica that
got it asks the other two for theirs and merges them.

![Dashboard](docs/screenshots/dashboard.png)

**A replica down**: `aircraft-maintenance-1` was just killed from the dashboard. k3s starts it again,
the entries leave it out of traffic meanwhile, and the requests keep being answered (failed: 0).

![Dashboard with a replica down](docs/screenshots/dashboard-failure.png)

**Forwarding between replicas**: a read on a replica that holds the aircraft, and one on a replica
that does not, which asks its peers (`X-Data-Node` names the one that had it); its log shows each
peer asked, under the request's correlation id.

![Forwarding](docs/screenshots/forwarding.png)

**Postman**: the forwarding folder, and the whole collection (none failed).

![Postman, forwarding folder](docs/screenshots/postman-forwarding.png)

![Postman, whole collection](docs/screenshots/postman-summary.png)

**HTTPS**: the virtual IPs answer only with HTTPS, with the entries' certificate; plain HTTP is
refused, and a client that does not trust the certificate stops.

![HTTPS](docs/screenshots/https.png)

**Audit trail**: one JSON line per request to the API on each replica's disk, also the refused ones
(403 for the technician).

![Audit trail](docs/screenshots/audit.png)

**API documentation**: Swagger UI of flight-ops, through its virtual IP.

![Swagger UI](docs/screenshots/swagger.png)

## Database Structure (Flyway)

Each service creates and changes its database through numbered SQL files in
`<service>/src/main/resources/db/migration`, applied by Flyway once and in order on every replica.
Hibernate only checks that the database matches the entities (`ddl-auto=validate`): a service whose
entities and migrations disagree does not start, and its tests fail.

- **Changing an entity** (new field, new table, new rule): add a new file with the next number,
  e.g. `V3__add_route_notes.sql`. Never edit a file that was already pushed: databases that
  applied it would not see the change.
- **A file can also fix data** before changing the structure (see
  `airports-routes/.../V2__one_route_per_origin_and_destination.sql`).
- **A new service** starts with `V1__initial_schema.sql`, and the same two lines in its
  `application.properties` (`ddl-auto=validate`, `flyway.baseline-on-migrate=true`).
- What the replicas of a service share (event store, departure slots, Saga state) is in a PostgreSQL, with
  its own files in `db/event-store`, `db/slot-store` and `db/saga-store`
  ([ADR 0007](docs/adr/0007-shared-stores.md)).
- Databases created before Flyway (by Hibernate) are taken as being at version 1, and get only the
  later files.

## Testing

In each module, JUnit tests are organised to mirror the same three-layer structure as the source code:

```
<service>/src/test/java/aisafe/
├── <context>/
│   ├── domain/          # Entity and value object rules
│   ├── application/     # Use case behaviour with mocked repositories
│   └── infrastructure/  # Controller slice tests (MockMvc), JPA adapters, replication
└── architecture/        # ArchitectureTest: layering rules (ArchUnit)
```

To run all tests:

```bash
./mvnw test
```

End to end, against the cluster (`deploy/test.sh` runs the TLS checks and every Postman collection):

- **Postman** ([`docs/postman/`](docs/postman/README.md)): local access, forwarding between replicas, aggregation, catalogs, calls between services, roles, failures.
- **Failure test** (`deploy/manifests/failure-test.sh`): requests without pause while replicas and VMs fail, counting the requests that failed.
- **Demo dashboard** (`deploy/dashboard/dashboard.sh`): a live map of the machines, replicas and requests, to see forwarding, retries and failures as they happen ([deploy/README.md](deploy/README.md#watching-it-live-demo-dashboard)).

## Team Tooling

### Diagram Generation

PlantUML `.puml` files live in `puml/` subfolders: `docs/puml/` for the whole system and `docs/<service>/puml/` for each service. To generate the corresponding `.svg` files:

```bash
# Unix / macOS (requires plantuml on PATH)
bash scripts/generate-svg.sh

# Windows
scripts/generate-svg.ps1
```

Use the `-l` flag to preview which files would be converted without actually generating them.

## Documentation

- Technical report of Assignment 3: [`docs/report/README.md`](docs/report/README.md).
- Distributed system (SIDIS): [`docs/README.md`](docs/README.md), with one folder per service ([aircraft-maintenance](docs/aircraft-maintenance/README.md), [airports-routes](docs/airports-routes/README.md), [flight-ops](docs/flight-ops/README.md)).
- Use cases, contracts and global artifacts of the distributed system (as in the monolith's documentation): [`docs/system-documentation/`](docs/system-documentation/README.md): every user story with its SSD and SD, the contracts C1-C5, glossary and FURPS+.
- Team and tasks: [`docs/TeamMembersAndTasks.md`](docs/TeamMembersAndTasks.md).
- Deployment: [`deploy/README.md`](deploy/README.md).
- PSOFT monolith - use cases, glossary, FURPS+, domain model, Postman collection, and client Q&A: [`docs_monolith/README.md`](docs_monolith/README.md).
