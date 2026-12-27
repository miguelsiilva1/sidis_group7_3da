# 6. Resilience: patterns and failure experiments (WP3)

**Authors:** Vasco Magolo (the calls of `flight-ops` to `airports-routes` and the degradation), Diogo
Nogueira (the other interactions, 6.1 and 6.2).

Every interaction, HTTP or RabbitMQ. A pattern is applied where a failure is expected and its effect can
be bounded; a row without a breaker or a retry says why.

| Interaction | Failure Modes | Patterns Applied | Configuration (G = 7) | Rationale |
|---|---|---|---|---|
| `flight-ops → airports-routes` (HTTP/AMQP T2, C2, C5) | Latency, outage, broker timeout | Timeout, Bulkhead, Circuit Breaker, Retry (exp backoff + jitter), Fallback | **3 attempts** (100ms base, 2x, 0.5 jitter), **50%** failure rate over **17 calls**, **950 ms** timeout, bulkhead 10 concurrent / 100 ms wait | Mandatory Table 1 values; domain 404/409 bypass retry and CB |
| `flight-ops → airports-routes`, C2 (gRPC) | the same; a replica gone without closing its connection | the same patterns, around each call; deadline; keepalive | the same values: the deadline is the **950 ms** of the timeout, gRPC's own retries are off; keepalive every **10 s**, answer in **3 s** | A deadline also stops the work on the other side ([ADR 0011](../adr/0011-route-queries-over-grpc.md)) |
| `flight-ops` query side when `airports-routes` CB is OPEN | Downstream outage | Fallback (last-known cache + stale headers) | `X-Data-Stale: true`, `X-Stale-Source: airports-routes`, `Warning: 110 - "Response is Stale"` | Keeps reads available while clearly flagging stale data |
| `flight-ops` command side when `airports-routes` CB is OPEN | Downstream outage | Fail-fast | `503 Service Unavailable`, `Retry-After: 30` | Prevents starting doomed SFO Sagas |
| `flight-ops → aircraft-maintenance`, T3 and its compensation (`flightcopy.record`, RabbitMQ) | no replica answers, its database down (F2), broker slow | Timeout, one resend, compensation, retry of the compensation | reply timeout and expiry **5 s**; resent **once**; a failed compensation sent again every **5 s**; a Saga left halfway claimed by any replica every **10 s** | T3 is idempotent (ADR 0010), so a resend is safe; the expiry stops a late decision. No breaker: three replicas share the queue, so one down is no outage |
| `aircraft-maintenance → its event store` (shared PostgreSQL) | database down | Timeout, Fallback | connection wait **1 s** (`SharedDatabase`); one aircraft read from the projection; writes and T3 fail; readiness goes down | Hikari's 30 s held the T3 consumers past the 5 s of a command (first F2 run) |
| `flight-ops → Saga store`, `airports-routes → slot store` (shared PostgreSQL) | database down | Timeout | connection wait **1 s**; readiness goes down | a request fails at once instead of holding a thread |
| Domain events of A2 (outbox to `<service>.events`) | broker down | Retry until published | outbox read every **500 ms** | an event waits in its service's database, never lost |
| `aircraft.*` events, from the event store | broker down, a replica stopping mid-batch | Retry from a checkpoint | every **500 ms** after the shared checkpoint | any replica publishes the batch again; read models ignore an older change |
| Read models of A2 | an event lost or late | Reconciliation | checked every **60 s**, full snapshot every **5 min** | repaired without anyone acting |
| Replica to replica over HTTP (A1, `/internal`) | peer down or slow | Timeout, Retry with backoff, Circuit Breaker per peer | connect **500 ms**, read **2 s** (writes **10 s**); **1** retry after **100 ms**; breaker opens after **3** failures for **10 s** | AP: a query is answered with the peers that answered |
| Service tokens (Keycloak) | Keycloak down or slow | Timeout, cache, Retry | connect **1 s**, read **3 s**; renewed at 4/5 of its life, the current one used until **5 s** before expiry | a token lasts 15 min, so Keycloak may be down for most of it |
| User token validation (JWKS) | Keycloak down | Timeout, cache | connect **1 s**, read **3 s**; keys kept in memory | Keycloak is needed only for a key not seen yet |
| Client → entry → replicas (Envoy in k3s, nginx in compose) | replica down or slow | Timeout, Retry on another replica, health check | k3s: `/readyz` every **1 s**; a GET tried on up to **3** replicas, **5 s** each; a write repeated only if it never reached one; compose: next replica on a connection error | a read is safe to repeat, a write may be applied already |
| AMQP dead letters | poison message, expired command | Retry, then DLQ (`<service>.dead-letter`) | **3 attempts**, after 1 s and 2 s; `delivery-limit = 5`; commands expire after 5 s | a passing failure loses nothing; a lasting one stops after 3 s (6.1) |

## 6.1 Dead Letters: Inspecting and Reprocessing

**Author:** Diogo Nogueira.

`deploy/dead-letters.py` works through the RabbitMQ management API (commands in `deploy/README.md`,
"Dead letters"): `list` counts the messages of each `<service>.dead-letter`; `show <service>` gives each
one without taking it out (event or command, the queue it died in, the reason, the correlation id);
after the cause is fixed, `reprocess <service>` saves them to `deploy/.dead-letters/` and sends each event
back to the read-model queue of the one replica that failed it, where applying it twice changes nothing.
Commands are not sent again, since their Saga has already compensated; `discard <service>` drops them.

Verified in compose: a malformed event reached the dead-letter queue of all 9 replicas after 3 attempts,
`show` gave its queue, reason and correlation id, and `reprocess` sent each back to its own replica; a
valid event was applied by its replica alone.

## 6.2 Failure Experiments

**Author:** Diogo Nogueira.

**Method.** `deploy/compose/experiment.py` sends SFO Sagas without pause from 4 clients for 90 s (each
on its own aircraft and day, so no rule refuses one) and reads CS-TKA once a second; the fault lasts from
20 s to 50 s. Afterwards it compares, for every flight, its v3 status with the last decision in the
aircraft's stream. Each experiment ran in compose (23 December) and in a fresh k3s cluster with
observability (24 December); every request, read and trace id is in `docs/report/experiments/`.

**Steady state:** every Saga 201 and `CONFIRMED` (p95 0.2 to 0.5 s), every read 200, every `CONFIRMED`
flight reserved and no reservation without one. These invariants held after all four runs.

### Experiment 1: a participant instance stopped in the middle of SFO Sagas

- **Hypothesis.** A T3 held by the stopped replica is decided by another after the resend (5 s) or after
  the broker gives it back; a command decided twice changes nothing, and recovery needs no action.
- **Fault.** Compose: `docker pause aircraft-maintenance-1` (it holds its command unanswered), unpaused
  30 s later. k3s: `kubectl delete pod aircraft-maintenance-1 --force`, restarted by its StatefulSet.

| Run | Sagas | Answers during the fault | p95 during the fault | Twice decided | After the run |
|---|---|---|---|---|---|
| compose `participant-20261223T163913` | 2420 | all 201 | 0.14 s | 1 | 2420 `CONFIRMED`, 2420 reserved |
| k3s `participant-k3s-20261224T125858` | 1934 | all 201 | 0.28 s | 0 | 1934 `CONFIRMED`, 1934 reserved |

- **Observed.** The hypothesis holds. In compose, flight 1901 waited 5.1 s: `aircraft-maintenance-0`
  decided its T3 after the resend, and `aircraft-maintenance-1` decided it again with no new event when it
  came back. In k3s no Saga waited, because the killed replica's connection closed and the broker gave its
  command away at once; the ready replicas went from 3 to 2 for about 25 s.
- **Conclusion.** The idempotent T3 makes the resend safe. Reads waited up to 27 s in compose, where nginx
  keeps sending to the paused replica; Envoy checks `/readyz` every second, and every read answered.

### Experiment 2 (F2): the database of Aircraft & Maintenance unavailable during SFO Sagas

- **Hypothesis.** T3 fails, the orchestrator compensates T2 and T1, and the client gets 503 within the 5 s
  of T3; a release that cannot be stored is kept by flight-ops and resent; recovery needs no action.
- **Fault.** The shared PostgreSQL stopped for 30 s (`docker stop`, or the StatefulSet scaled to 0).
- **First compose run: refuted.** Consistency held, but refusals took 15 to 20 s: each request waited
  Hikari's default 30 s for a connection. The shared stores now wait 1 s (`SharedDatabase`).

| Run | Sagas during the fault | Answers | p50 / p95 | Reads during the fault | After the run |
|---|---|---|---|---|---|
| compose `database-20261223T164044` | 35 | all 503 | 4.0 s / 5.5 s | all 200, from the projection | 1135 `CONFIRMED`, 38 `ABORTED` and released |
| k3s `database-k3s-20261224T130116` | 35 | all 503 | 3.9 s / 4.9 s | 26 of 30 refused (503) by the entry | 593 `CONFIRMED`, 39 `ABORTED` and released |

- **Observed.** The hypothesis holds at p50, and at p95 in k3s (in compose a T3 and its resend wait 1 s
  each, so p95 is just over 5 s). The trace in [section 7](07-observability.md) shows T3 failing after 1 s on two replicas and the
  compensation of T2. In k3s the readiness follows the store, so the ready replicas went 3 to 0 and back
  6 s after the database, and the entry refused the reads itself (ADR 0009). `LatencyP95High` and
  `SagaCompensationRateHigh` fired.
- **Conclusion.** A database down gives fast, explicit refusals, no inconsistency, and recovery by itself.

The cluster runs also corrected three memory limits in the manifests (Keycloak's heap, Jaeger's trace
store, Grafana); the limits still open are in [section 11](11-known-limitations.md).
