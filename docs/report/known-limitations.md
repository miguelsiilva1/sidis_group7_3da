# Known Limitations and Possible Improvements

**Author:** Diogo Nogueira (draft gathering the limits written in each part; to be reviewed by Miguel
Silva and Vasco Magolo). Each limit is one the group measured or wrote down in its part; the section
that shows it is named in brackets.

## Consistency and the Sagas

- **T1 looks for an overlap in every flight of every replica.** `ScheduleFlightUseCase` reads
  `flightsAcrossReplicas.findAll()` and filters it in memory, inside a lock per aircraft, so the time of
  T1 grows with the number of flights of the whole system: on a cluster kept across runs, with about
  3700 flights, the steady-state p50 of a Saga went from 0.14 s to 1.1 s, almost all of it in T1
  before the first command (measured in the k3s cluster on 24 December). *Improvement:* ask only
  for the flights of the aircraft around the requested window, or leave the overlap rule to T3, which is
  already the authoritative check across replicas (2.3, ADR 0010).
- **The lock of T1 is per JVM.** Two overlapping Sagas sent to different flight-ops replicas can both pass
  T1; only T3 stops the second one, which is then compensated (2.3). The result is correct, but the
  second Saga does T2 and its compensation for nothing.
- **T3 has no circuit breaker.** While aircraft-maintenance cannot decide (F2), every Saga still sends
  T3, waits for its answer and sends it once more, so a client waits up to about 5 s for its 503 (5, 5.2).
  *Improvement:* a breaker on the T3 commands, like the one on airports-routes, would refuse new Sagas at
  once while it is open.
- **The events of T3 name the service, not the planner.** Finding who scheduled a flight takes the
  correlation id to flight-ops ([event-sourcing.md](event-sourcing.md)).

## Availability

- **One instance of Keycloak, of RabbitMQ and of each PostgreSQL on the laptop.** The brief allows it,
  but each is a single point of failure: without the event store there are no reservations, without the
  slot store no T2, without the Saga store no new Saga ([security-and-deployment.md](security-and-deployment.md),
  ADR 0007). *Improvement:* three RabbitMQ brokers (already the layout on three machines) and a
  replicated PostgreSQL (one primary and standbys, with automatic failover).
- **A shared store down takes its service out of the entry.** Readiness follows the database of the
  instance, as WP2 asks, so in k3s the entry refuses even the reads of aircraft (503) while the event
  store is down, although each replica could answer them from its projection (6, ADR 0009 amendment).
  *Improvement:* a readiness for writes and another for reads, so that the entry only stops sending the
  requests the replicas cannot answer.
- **Reprocessing dead letters is by hand.** `deploy/dead-letters.py` shows and reprocesses them on
  request, and an alert on a dead-letter queue that is not empty is missing (5.1).

## Data growth

- **An aircraft's snapshot holds every reservation it ever had.** After about 1800 reservations the
  snapshot of CS-TKA was 207 KB, written every 5 events and read by every T3 (measured in the event store
  of the k3s cluster). *Improvement:* keep in the state only the reservations that can still
  conflict with a new flight (those not yet ended), and the rest in the events only.
- **A replica's listings are up to half a second behind** a change made on another replica; reading
  the aircraft itself is always from its stream ([event-sourcing.md](event-sourcing.md)).

## Observability

- **Jaeger keeps its traces in memory, and only the last 5 minutes or so.** The idle services send about
  65 traces a second (the scheduled tasks of the outbox, the event relay and the mirror sync, and the
  `/readyz` probes; measured in Jaeger: 20 from flight-ops, 29 from aircraft-maintenance, 19 from
  airports-routes), so 20000 traces cover little more than one experiment. *Improvement:* leave
  the scheduled tasks and the probes out of the traces, and keep the traces in a store on disk.

## Security and deployment

- **Certificates are renewed by hand**, and **a token cannot be revoked** before its 15 minutes end
  ([security-and-deployment.md](security-and-deployment.md)).
- **During a Blue-Green switch**, a flight written in the last 3 s may not be found by its id for a
  moment ([security-and-deployment.md](security-and-deployment.md)).
- **One computer with 8 GB for Docker cannot run the observability tools and a Blue-Green deployment
  together**: 240 of 2141 requests failed when it was tried
  ([security-and-deployment.md](security-and-deployment.md)). The failure experiments were run without a
  Blue-Green deployment for this reason.
- **The compose environment has no health checks at its entry** (nginx), so a stopped replica still gets
  requests until its timeout; it is for development, and the experiments that measure availability were
  repeated in k3s, whose entry checks `/readyz` every second (5.2).
