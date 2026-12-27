# Architecture Decision Records (Assignment 3)

Each record has context, decision, alternatives and consequences. Status `Proposed` means the
group has not agreed on it yet; `Implemented`, that it is done and tested, and is accepted when the group merges it.

| # | Decision | Status |
|---|---|---|
| [0001](0001-keycloak-replaces-login.md) | Keycloak issues the tokens; the services keep validating them locally | Accepted |
| [0002](0002-departure-slot-capacity.md) | Slot capacity kept by a unique constraint, not by locks | Accepted |
| [0003](0003-certification-per-model.md) | "Certified for the category of the model" read as certified for the model | Accepted |
| [0004](0004-container-images.md) | Multi-stage Dockerfile, non-root, also on GitHub; Jib only without Docker | Accepted |
| [0005](0005-service-token-or-user-token.md) | Services call each other with their own token; only the same request keeps the user's | Accepted |
| [0006](0006-mutual-tls.md) | Mutual TLS in the services, with a private CA made by a script | Accepted |
| [0007](0007-shared-stores.md) | One small PostgreSQL per service, only for what its replicas must share | Accepted |
| [0008](0008-blue-green-flight-ops.md) | Blue-Green of flight-ops with the data copied between the two colours | Accepted |
| [0009](0009-aircraft-event-sourcing.md) | The aircraft from its event stream: a projection on every replica, no A1 replication | Accepted |
| [0010](0010-aircraft-reservation-t3.md) | Step T3 on the aircraft's stream: turnaround, R1 and planned maintenance | Accepted |
| [0011](0011-route-queries-over-grpc.md) | The route queries of flight-ops (C2) over gRPC | Implemented |
| [0012](0012-autoscaling-of-the-read-side.md) | Autoscaling of query replicas, apart from the ring that holds the data | Implemented |
