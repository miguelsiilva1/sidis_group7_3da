# 0007 - One small PostgreSQL per service, only for what its replicas must share

**Status:** Accepted (joins the work of three branches)

## Context
In Assignment 2 each replica has its own database (H2), and the replicas copy their changes to each
other. Assignment 3 asks for two stores shared by all the replicas of a service: the aircraft event
store, so that the expected version of a stream is checked in one place, and the state of the Saga
instances, so that a replica can finish what another one left halfway. The departure slots have the
same need: their capacity is a unique constraint ([ADR 0002](0002-departure-slot-capacity.md)). The
statement also says that replication and the other patterns of Assignments 1 and 2 stay in place.

## Decision
- Each replica keeps its H2 for everything Assignment 2 replicates (JPA, Flyway of `db/migration`).
- Each service gets one small PostgreSQL, used only by its own replicas:

| Service | Database | Holds | Migrations |
|---|---|---|---|
| aircraft-maintenance | `aircraft_events` | events and snapshots of the aircraft | `db/event-store` |
| airports-routes | `departure_slots` | slots reserved and capacities | `db/slot-store` |
| flight-ops | `sagas` | state of the SFO Sagas | `db/saga-store` |

- `SharedDatabase` (common) opens it with a connection pool and transactions of its own, apart from JPA.
- A Saga left halfway is taken by the replica whose write goes through (version column); the others
  leave it alone.
- Without the variables of the PostgreSQL, a replica uses an H2 in memory: enough for local
  development and tests, not shared.

## Alternatives
- **Everything of a service in one PostgreSQL**: tried in a branch. The three replicas then replicate
  into the same tables, which removes the replication of Assignment 2; the outbox could not be read
  (large objects outside a transaction), so no event was published; and one database down stops the
  whole service, reads included.
- **The shared stores replicated like the rest**: two replicas could accept the same version of a
  stream, or the same slot, at the same time.

## Consequences
- Each PostgreSQL is one instance: while it is down its service cannot run Sagas, reserve slots or append
  events, but the reads go on. Removing this last single point of failure needs a replicated PostgreSQL.
- A step that writes to both databases is not atomic: each is committed on its own.
- The connections to PostgreSQL use TLS, and the services check its certificate ([ADR 0006](0006-mutual-tls.md)).
