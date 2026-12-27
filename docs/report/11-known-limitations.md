# 11. Known limitations and possible improvements

**Author:** Diogo Nogueira, with the limits written by Miguel Silva, Vasco Magolo and Rui Marinheiro in their parts. Each
limit was measured or written down by the group; the section that shows it is in brackets.

## 11.1 Consistency and the Sagas

- **T1 still grows with the flights of one aircraft.** It read every flight of the system (p50 of a Saga from
  0.14 s to 1.1 s with about 3700 flights); it now reads only the aircraft's: p50 222 ms (p95 435 ms) from 0 to
  1471 flights, 322 ms (p95 481 ms) from 1471 to 2509 (k3s, 24 December). *Improvement:* an index by aircraft
  and time, or leave the overlap rule to T3, which is already authoritative (3.3, ADR 0010).
- **The lock of T1 is per JVM**, so two overlapping Sagas on different replicas can both pass it; T3
  stops the second, which then does T2 and its compensation for nothing (3.3).
- **T3 has no circuit breaker**: with aircraft-maintenance unable to decide (F2), every Saga still waits
  for T3 and its resend, up to about 5 s, for its 503 (6.2). *Improvement:* a breaker on the T3 commands.
- **T3 events name the service, not the planner**: the correlation id leads to the Saga in flight-ops.

## 11.2 Availability and data

- **One Keycloak, one RabbitMQ and one PostgreSQL per store.** Each is a single point of failure (ADR 0007).
  *Improvement:* three brokers and a replicated PostgreSQL with automatic failover.
- **A shared store down takes its service out of the entry.** Readiness follows the database, as WP2 asks,
  so in k3s even the aircraft reads, which the projection could answer, get 503 (6.2, ADR 0009).
  *Improvement:* separate readiness for reads and for writes.
- **Dead letters are reprocessed by hand**, and an alert on a non-empty dead-letter queue is missing (6.1).
- **A snapshot holds every reservation of the aircraft**: 207 KB at about 1800, read by every T3.
  *Improvement:* keep in the state only the reservations that have not ended.
- **A new query replica may stop answering** soon after it starts: it happened once, with 1 failed request of 50,720. The
  probe takes it out of the entry and it is started again in about a minute, but the cause was not found (9.7).
- **A replica's listings lag** a change made on another replica by up to 500 ms.

## 11.3 Observability, security and deployment

- **Jaeger keeps its traces in memory**, about the last 33 minutes: idle services send about 10 traces a second,
  after the scheduled tasks and the probes were left out (68 before). *Improvement:* keep the traces on disk.
- **Certificates are renewed by hand**, and **a token cannot be revoked** before its 15 minutes end
  ([section 8](08-security.md)).
- **During a Blue-Green switch**, a flight written in the last 3 s may not be found by its id for a moment.
- **8 GB for Docker cannot hold the observability tools and a Blue-Green deployment together** (240 of
  2141 requests failed), so the experiments ran without one.
- **The compose entry (nginx) has no health checks**; the availability experiments were repeated in k3s.
