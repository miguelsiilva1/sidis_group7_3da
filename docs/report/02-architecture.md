# 2. Architecture: C4, dynamic views and deployment

**Authors:** Vasco Magolo (2.1 to 2.5), Diogo Nogueira (2.6).

The decisions behind this architecture are in the [ADRs](../adr/README.md).

## 2.1 C4 Context

```mermaid
flowchart LR
    FP["Flight Planner / ATCC"] --> AISafe["AISafe Platform"]
    ME["Maintenance Engineer"] --> AISafe
    AU["Auditor (read-only)"] --> AISafe
    AD["Admin"] --> AISafe
    AISafe --> KC["Keycloak (OAuth2/OIDC)"]
```

## 2.2 C4 Container

```mermaid
flowchart TB
    Client["REST Clients (Postman / Newman / k6)"] --> Envoy["Envoy Entry (TLS)"]
    Envoy --> AM["aircraft-maintenance (3 replicas, mTLS)"]
    Envoy --> AR["airports-routes (3 replicas, mTLS)"]
    Envoy -->|"listings, reports"| ARQ["airports-routes-read (1 to 4 query replicas, HPA)"]
    Envoy --> FO["flight-ops (3 replicas, Blue-Green, mTLS)"]
    FO -->|"C2: gRPC, mTLS"| AR
    FO --> MQ["RabbitMQ Quorum Cluster (TLS)"]
    MQ -->|"events"| ARQ
    AR --> MQ
    AM --> MQ
    FO --> PGF["PostgreSQL: sagas (shared)"]
    AR --> PGA["PostgreSQL: departure_slots (shared)"]
    AM --> PGM["PostgreSQL: aircraft_event (shared)"]
    AM -.-> KC["Keycloak (JWT / JWKS / Client Credentials)"]
    AR -.-> KC
    FO -.-> KC
    FO -.-> OTEL["Jaeger (OTLP HTTP :4318)"]
    AR -.-> OTEL
    AM -.-> OTEL
    Prom["Prometheus"] --> FO
    Prom --> AR
    Prom --> AM
    Prom --> Envoy
    Prom --> MQ
    Graf["Grafana"] --> Prom
    Graf --> Loki["Loki (via Fluent Bit)"]
    Graf --> OTEL
```

## 2.3 C4 Component — SFO Saga Orchestrator (`flight-ops`)

```mermaid
flowchart TB
    C2["FlightController (v2, Deprecation/Sunset)"] --> UC["ScheduleFlightUseCase"]
    C3["FlightV3Controller (v3, A3 status object)"] --> UC
    UC --> SP["SagaStatePort / SagaStateService"]
    SP --> SR["SagaInstanceRepository (SharedDatabase)"]
    UC --> SLOT["SlotReservationPort / MessagingSlotReservation"]
    UC --> FL["Fleet (MessagingFleet / HttpFleet)"]
    UC --> MET["SagaMetrics (Micrometer)"]
    REC["SagaRecoveryService"] --> SR
    REC --> SLOT
    REC --> FL
    REC --> MET
    SLOT --> RES["AirportsRoutesResilience (Resilience4j G=7)"]
    FL --> RES
```

## 2.4 SFO Saga Sequence — Success & Compensation

```mermaid
sequenceDiagram
    participant Client
    participant FO as flight-ops
    participant SDB as PostgreSQL (sagas)
    participant AR as airports-routes
    participant AM as aircraft-maintenance

    Client->>FO: POST /api/v3/flights
    FO->>FO: T1 (own tx): save flight PENDING
    FO->>SDB: startSaga (IN_PROGRESS, T1_PENDING)
    FO->>SDB: markSlotPending (intent)
    FO->>AR: T2 AMQP slot.reserve (with traceparent)
    alt Slot reserved
        AR-->>FO: RESERVED
        FO->>SDB: markSlotReserved (T2_SLOT_RESERVED)
        FO->>SDB: markAircraftPending (intent)
        FO->>AM: T3 AMQP flightcopy.record (SCHEDULED)
        alt Aircraft reserved
            AM-->>FO: 200 OK
            FO->>SDB: markAircraftReserved (T3_AIRCRAFT_RESERVED)
            FO->>AR: C5 AMQP flightcopy.record
            FO->>FO: T4 (own tx): mark flight SCHEDULED
            FO->>SDB: markCompleted (COMPLETED)
            FO-->>Client: 201 Created (status.code = CONFIRMED)
        else Conflict or reply lost
            AM--xFO: 409 / timeout
            FO->>AM: Compensate T3 (CANCELED copy, idempotent)
            FO->>AR: Compensate T2 (slot.release, idempotent)
            FO->>FO: Compensate T1 (own tx: CANCELED)
            FO->>SDB: markCompensated
            FO-->>Client: 409 / 503
        end
    else Slot rejected or reply lost
        AR--xFO: REJECTED / timeout
        FO->>AR: Compensate T2 if reply lost (slot.release)
        FO->>FO: Compensate T1 (own tx: CANCELED)
        FO->>SDB: markCompensated
        FO-->>Client: 409 / 503
    end
```

## 2.5 SFO Saga State Machine

```mermaid
stateDiagram-v2
    [*] --> T1_PENDING: T1 saved PENDING
    T1_PENDING --> T2_SLOT_RESERVED: T2 RESERVED
    T1_PENDING --> COMPENSATING: T2 rejected or lost
    T2_SLOT_RESERVED --> T3_AIRCRAFT_RESERVED: T3 accepted
    T2_SLOT_RESERVED --> COMPENSATING: T3 rejected or lost
    T3_AIRCRAFT_RESERVED --> COMPLETED: C5 (pivot) + T4 SCHEDULED
    T3_AIRCRAFT_RESERVED --> COMPENSATING: C5 conflict or error
    COMPENSATING --> COMPENSATING: T2/T3 compensation failed (retry)
    COMPENSATING --> COMPENSATED: T3, T2, T1 undone
    COMPLETED --> [*]
    COMPENSATED --> [*]
```

## 2.6 Deployment View (Kubernetes)

**Author:** Diogo Nogueira (from `deploy/manifests/` and `deploy/setup.sh`).

The delivered system runs on k3s. On one computer (`deploy/config.laptop.sh`) it is one node inside a
Docker container, whose ports 10441-10447 stand in for the virtual IPs; on three machines MetalLB
announces the virtual IPs and RabbitMQ runs 3 brokers. Every connection between pods uses mutual TLS
with the group's CA, and the readiness of each replica covers its H2, its shared PostgreSQL and RabbitMQ.

```mermaid
flowchart TB
    Client["Clients: Postman / Newman / k6"] -->|"HTTPS :10441-10443"| Entry
    Client -->|"HTTPS :10445"| KC
    Client -->|"HTTPS :10447"| Graf

    subgraph Node["k3s node (Docker container aisafe-k3s, or 3 VMs)"]
        subgraph NS1["namespace aisafe"]
            Entry["DaemonSet entry (Envoy): one per node, health check /readyz every 1 s"]
            subgraph Apps["StatefulSets of the services, 3 replicas each, own H2 per pod"]
                AM["aircraft-maintenance-0..2"]
                AR["airports-routes-0..2"]
                FO["flight-ops-0..2 (blue), flight-ops-green-3..5 during Blue-Green"]
            end
            ARQ["StatefulSet airports-routes-read: 1 to 4 query replicas (HPA)"]
            PGM[("StatefulSet postgres-aircraft-maintenance: event store, 1 Gi PVC")]
            PGA[("StatefulSet postgres-airports-routes: departure slots, 1 Gi PVC")]
            PGF[("StatefulSet postgres-flight-ops: Saga state, 1 Gi PVC")]
            MQ["StatefulSet rabbitmq: 1 broker (3 on three machines), TLS :5671"]
            KC["StatefulSet keycloak: 1 instance"]
        end
        subgraph NS2["namespace observability"]
            Prom["Deployment prometheus + alerts"]
            Graf["Deployment grafana"]
            Loki["Deployment loki"]
            Jaeger["Deployment jaeger (all-in-one, OTLP :4318)"]
            FB["DaemonSet fluent-bit: container logs to Loki"]
        end
    end

    Entry --> AM & AR & FO & ARQ
    FO -->|"gRPC :9082"| AR
    MQ --> ARQ
    AM --> PGM
    AR --> PGA
    FO --> PGF
    AM & AR & FO <--> MQ
    AM & AR & FO -.->|"JWKS, Client Credentials"| KC
    AM & AR & FO -.->|"traces"| Jaeger
    Prom -->|"scrape :9090"| AM & AR & FO
    FB --> Loki
    Graf --> Prom & Loki & Jaeger
```

Each pod of the services has a ConfigMap (the common settings), Secrets (certificates `tls-...`, the
client secret from `keycloak-realm`, the passwords from `aisafe-rabbitmq` and `aisafe-postgres`, made
by `setup.sh` and never stored in Git), liveness, readiness and startup probes on the management port
9090, requests of CPU and memory, and a memory limit.
