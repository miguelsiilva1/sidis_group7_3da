# 6. Resilience: patterns and failure experiments (WP3)

**Authors:** Vasco Magolo (the calls of `flight-ops` to `airports-routes` and the degradation), Diogo
Nogueira (the other interactions, 6.1 and 6.2).

Every interaction between components, synchronous (HTTP) or asynchronous (RabbitMQ), with what can go
wrong and what is done about it. Patterns are applied where a failure is expected and its effect can be
bounded, not everywhere: an interaction without a breaker or a retry says why.

| Interaction | Failure Modes | Patterns Applied | Configuration (G = 7) | Rationale |
|---|---|---|---|---|
| `flight-ops → airports-routes` (HTTP/AMQP T2, C2, C5) | Latency, outage, broker timeout | Timeout, Bulkhead, Circuit Breaker, Retry (exp backoff + jitter), Fallback | **3 attempts** (100ms base, 2x, 0.5 jitter), **50%** failure rate over **17 calls**, **950 ms** timeout, bulkhead 10 concurrent / 100 ms wait | Mandatory Table 1 values; domain 404/409 bypass retry and CB |
| `flight-ops` query side when `airports-routes` CB is OPEN | Downstream outage | Fallback (last-known cache + stale headers) | `X-Data-Stale: true`, `X-Stale-Source: airports-routes`, `Warning: 110 - "Response is Stale"` | Keeps reads available while clearly flagging stale data |
| `flight-ops` command side when `airports-routes` CB is OPEN | Downstream outage | Fail-fast | `503 Service Unavailable`, `Retry-After: 30` | Prevents starting doomed SFO Sagas |
| `flight-ops → aircraft-maintenance`, step T3 and its compensation (command `flightcopy.record` over RabbitMQ) | no replica answers (stopped, restarting), its database down (F2), the broker slow | Timeout, one resend, compensation, retry of the compensation | reply timeout and message expiry **5 s** (`aisafe.commands.timeout-ms`); resent **once**; a compensation that fails is stored and sent again every **5 s**; a Saga left halfway is claimed by any replica every **10 s** | T3 is idempotent per flight (ADR 0010), so a resend is safe; it covers a replica that took the command and stopped (experiment 1: the Saga was confirmed after 5.1 s). The expiry stops a command from being decided after the orchestrator gave up. No circuit breaker: the queue is shared by three replicas, so one replica down is not an outage of the service, and with the database down the service still answers (F2: 503 within 6 s) |
| `aircraft-maintenance → its event store` (shared PostgreSQL) | database down or unreachable | Timeout, Fallback | wait for a connection **1 s** (`SharedDatabase`); reading one aircraft falls back to the replica's projection; writes and T3 fail | Hikari's default of 30 s held the T3 consumers far past the 5 s of a command (first F2 run, 6.2); 1 s is enough for a pool on the same network. The projection keeps reads answered (ADR 0009) |
| `flight-ops → Saga store`, `airports-routes → slot store` (shared PostgreSQL) | database down or unreachable | Timeout | wait for a connection **1 s** (`SharedDatabase`) | as above: a request fails at once instead of holding a thread for 30 s |
| Domain events of A2 (`<service>.events`, from each service's outbox) | broker down | Retry until published | outbox read every **500 ms** (`aisafe.replication.dispatch-interval-ms`) | an event waits in the database of its service and is published late, never lost |
| `aircraft.*` events, from the aircraft's event store | broker down, a replica that stops in the middle of a batch | Retry from a checkpoint | every **500 ms** after the checkpoint shared by the replicas | a batch not published is published again by any replica; the read models ignore a change not later than the one they hold |
| Read models of A2 (consumers of the events) | an event lost or applied late | Reconciliation | checked against the owner every **60 s**, a full snapshot every **5 min** | a read model that missed an event is repaired without anyone acting |
| Replica to replica over HTTP (A1 query forwarding and replication, `/internal`) | peer down or slow | Timeout, Retry with exponential backoff, Circuit Breaker per peer | connect **500 ms**, read **2 s** (writes **10 s**); **1** retry after **100 ms**; the breaker opens after **3** failures in a row, for **10 s** | AP (Assignment 1): a query is answered with the peers that answered, and a dead peer stops costing time after 3 failures |
| Service tokens (Client Credentials, Keycloak) | Keycloak down or slow | Timeout, cache, Retry | connect **1 s**, read **3 s**; renewed at 4/5 of the token's life; when that fails, the current token is used until **5 s** before it expires, and Keycloak is asked again after **5 s** | a token lasts 15 min, so Keycloak can be down for most of that without the internal calls failing |
| Validation of user tokens (JWKS of Keycloak) | Keycloak down | Timeout, cache | connect **1 s**, read **3 s**; the keys are kept in memory | tokens are validated locally: Keycloak is needed only to fetch a key the service has not seen |
| Client → entry → replicas (Envoy in k3s, nginx in compose) | replica down, stopped or slow | Timeout, Retry on another replica | k3s: a GET is tried on up to **3** replicas, **5 s** each, **60 s** in all; a write is repeated only when it never reached a replica; compose: connect timeout **1 s**, the next replica on a connection error | a read is safe to repeat, a write may already have been applied. Experiment 1 shows the gap in compose: reads of a stopped replica waited 27 s |
| AMQP dead letters | Poison message / expired command | Retry, then DLQ (`aisafe.dead-letter`, `<service>.dead-letter`) | listener retry: **3 attempts**, after 1 s and 2 s; then `default-requeue-rejected = false`; `delivery-limit = 5` for a consumer that dies holding the message; commands expire after 5 s | A failure that passes (a busy database) does not lose the event; one that stays stops after 3 s instead of looping. Inspected and reprocessed with `deploy/dead-letters.py` (6.1) |

## 6.1 Dead Letters: Inspecting and Reprocessing

**Author:** Diogo Nogueira.

`deploy/dead-letters.py` reads the dead-letter queues through the RabbitMQ management API
(`deploy/README.md`, "Dead letters", has the commands for compose and for the cluster):

1. `list` gives the number of messages of each `<service>.dead-letter`.
2. `show <service>` gives each one without taking it out: event or command, the queue it died in
   (`x-death`), the reason (`rejected` after the 3 attempts, `expired` for a command nobody took),
   when, and the correlation id, to find it in the logs and in Jaeger.
3. After the cause is fixed, `reprocess <service>` takes the messages out, copies them to
   `deploy/.dead-letters/`, and sends each event back to the read-model queue of the one replica that
   could not apply it (the default exchange, by queue name), not to every replica again. An event
   applied twice changes nothing: a read model keeps a row only when the event is newer than it
   (stamps of Assignment 2). One that fails again comes back after its 3 attempts, marked as sent
   back before.
4. Commands are not sent again: their sender gave up after 5 s, and a Saga then compensated, so
   nobody waits for the answer. They stay for `show`; `discard <service>` empties the queue.

Verified in compose: a malformed event published on `aircraft-maintenance.events` reached the
dead-letter queue of each of the 9 replicas' queues after 3 attempts (`Retry Policy Exhausted` in
their logs); `show` gave its queue, reason and correlation id; `reprocess` sent each back to its own
replica, where it failed again and returned marked as reprocessed. A valid event put in
`flight-ops.dead-letter` as if it had died on `flight-ops-0` was applied by `flight-ops-0` alone on
`reprocess`, and a command was kept in its queue until `discard`.

## 6.2 Failure Experiments

**Author:** Diogo Nogueira.

**Method.** `deploy/compose/experiment.py` sends SFO Sagas without pause from 4 clients for 90 s, each
for its own aircraft (CS-TKA or CS-TKC) and day, so that no rule of T2 or T3 refuses one in the steady
state, and reads CS-TKA once a second. The fault starts at 20 s and ends at 50 s. Afterwards the runner
waits for no Saga to be left halfway and compares, for every flight of the run, the v3 status in
flight-ops with the last decision in the aircraft's stream (`GET /api/v3/aircraft/{id}/events`). Each
experiment was run in compose (23 December) and again in a k3s cluster built from scratch with
observability (24 December). The summaries, with every request, read, correlation id and trace id, are
in `docs/report/experiments/`, with the dashboard captures of the k3s runs.

**Steady state**, the same everywhere: every Saga 201 and `CONFIRMED`, p95 between 0.2 and 0.5 s; every
read 200; afterwards every `CONFIRMED` flight has its aircraft reserved, and no reservation is left without
a `CONFIRMED` flight. These invariants held after all four runs.

### Experiment 1: a participant instance stopped in the middle of SFO Sagas

- **Hypothesis.** A T3 command held by the stopped replica is decided by another one, after the
  orchestrator sends it again (5 s) or after the broker gives it back; the Saga goes on, a few seconds
  late. A command decided twice changes nothing (ADR 0010), no Saga is left halfway, and nothing needs to
  be done to recover.
- **Fault.** Compose: `docker pause` of `aircraft-maintenance-1`, one of the three replicas that take the
  T3 commands (SIGSTOP, with the command it holds unanswered), `docker unpause` 30 s later. k3s:
  `kubectl delete pod aircraft-maintenance-1 --grace-period=0 --force`, and its StatefulSet starts it again.

| Run | Sagas | Answers during the fault | p95 during the fault | Twice decided | After the run |
|---|---|---|---|---|---|
| compose `participant-20261223T163913` | 2420 | all 201 | 0.14 s | 1 | 2420 `CONFIRMED`, 2420 reserved |
| k3s `participant-k3s-20261224T125858` | 1934 | all 201 | 0.28 s | 0 | 1934 `CONFIRMED`, 1934 reserved |

- **Observed.** The hypothesis holds. In compose, the Saga of flight 1901 (correlation id
  `65ef8f9e-aabf-468f-b4aa-22dee299bade`) was sent as the replica stopped and waited 5.1 s: its T3 was
  decided by `aircraft-maintenance-0` after the resend, and decided again without any new event by
  `aircraft-maintenance-1` when it came back. In k3s no Saga waited: the killed replica's connection
  closed, so the broker gave its command to the other replicas at once. The dashboard shows the ready
  replicas of aircraft-maintenance going from 3 to 2 for about 25 s, and the queue of the stopped
  replica's read model filling to about 300 events and emptying when it was back.
- **Conclusion.** The idempotent T3 makes the resend safe, and recovery needs no action. In compose the
  reads of CS-TKA waited up to 27 s, because nginx keeps sending requests to the paused replica; the k3s
  entry (Envoy) checks `/readyz` every second and gives up a try after 5 s, and every read answered.

### Experiment 2 (F2): the database of Aircraft & Maintenance unavailable during SFO Sagas

- **Hypothesis.** Without its event store, aircraft-maintenance answers T3 with an error; the
  orchestrator compensates T2 and T1, and the client gets 503 within the 5 s it waits for T3, with no
  flight left halfway. The release of T3 that cannot be stored either is kept by flight-ops and sent again.
  When the database is back, Sagas are confirmed again without any action.
- **Fault.** The PostgreSQL shared by the three replicas: `docker stop` and `docker start` 30 s later in
  compose, `kubectl scale statefulset/postgres-aircraft-maintenance --replicas=0` and `--replicas=1` in k3s.
- **First compose run: hypothesis refuted.** Consistency held, but the refusals took 15 to 20 s and the
  Sagas almost stopped: each request waited Hikari's default of 30 s for a connection, holding a consumer
  of the T3 commands that long. The pool of the shared stores (`SharedDatabase`) now waits 1 s.

| Run | Sagas during the fault | Answers | p50 / p95 | Reads during the fault | After the run |
|---|---|---|---|---|---|
| compose `database-20261223T164044` | 35 | all 503 | 4.0 s / 5.5 s | all 200, from the projection | 1135 `CONFIRMED`, 38 `ABORTED` and released |
| k3s `database-k3s-20261224T130116` | 35 | all 503 | 3.9 s / 4.9 s | 26 of 30 refused (503) by the entry | 593 `CONFIRMED`, 39 `ABORTED` and released |

- **Observed.** After the change, the hypothesis holds at p50 everywhere and at p95 in k3s; in compose
  the p95 is just above 5 s, because a T3 and its resend wait 1 s each for a connection. The trace of a
  refused Saga ([section 7](07-observability.md)) shows T2, the T3 command failing after 1 s ("Failed to obtain JDBC Connection")
  on two replicas, and the compensation of T2. In k3s the readiness of the replicas follows the store
  ([section 7](07-observability.md)): the ready replicas of aircraft-maintenance went from 3 to 0 and back about 6 s after the
  database started, so the entry refused the reads itself instead of letting the projection answer them
  as in compose (ADR 0009 amendment). No pod was restarted. `LatencyP95High` and
  `SagaCompensationRateHigh` fired.
- **Conclusion.** A database that is down gives fast, explicit refusals and no inconsistency, and the
  system recovers by itself; the releases kept by flight-ops were stored once the database was back.

Running in the cluster also showed three limits of the deployment, corrected in its manifests: Keycloak
was OOMKilled at start with a heap of 60% of its limit (now a fixed `-Xmx384m`), Jaeger's memory store
filled its 384 MiB (now at most 20000 traces), and Grafana was OOMKilled at 512 MiB drawing the dashboard
(now 1 GiB). The limits still open are in [section 11](11-known-limitations.md).
