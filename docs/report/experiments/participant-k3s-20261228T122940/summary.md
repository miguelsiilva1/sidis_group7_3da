# A participant instance stopped in the middle of SFO Sagas

Run of `deploy/compose/experiment.py participant --k3s` on 2026-12-28, on the k3s cluster: 4 clients sending SFO Sagas without pause for 90 s, each for its own aircraft (CS-TKA, CS-TKC) and day, and one read of CS-TKA per second.

**Hypothesis.** The command the killed replica had taken goes back to the queue when its connection drops, and another replica decides it on the aircraft's stream (or the orchestrator, without an answer in 5 s, sends it once more); the Saga goes on, a few seconds late. A command decided twice changes nothing (idempotent). Every Saga ends CONFIRMED with its aircraft reserved, or ABORTED with it not reserved; none stays halfway, and the replica comes back without any action.

**Fault.** kubectl delete pod aircraft-maintenance-1 --grace-period=0 --force: the replica, which takes the T3 commands with the two others, is killed at once (SIGKILL), with the command it had taken and not answered; its StatefulSet starts it again by itself.

**Timeline (UTC).**

- run started 2026-12-28T12:29:40.432Z
- fault injection started 2026-12-28T12:30:00.442Z (+20.0 s)
- fault injected 2026-12-28T12:30:00.987Z (+20.6 s)
- fault removal started 2026-12-28T12:30:30.437Z (+50.0 s)
- fault removed 2026-12-28T12:30:41.585Z (+61.2 s)
- traffic stopped 2026-12-28T12:31:21.901Z (+101.5 s)
- checked 2026-12-28T12:31:22.317Z (+101.9 s)

**Sagas by phase.**

| Phase | Sagas | Answers | p50 ms | p95 ms | max ms |
|---|---|---|---|---|---|
| steady | 151 | 201: 151 | 506 | 889 | 1202 |
| fault | 206 | 201: 206 | 499 | 1048 | 1658 |
| recovery | 400 | 201: 400 | 448 | 826 | 2074 |

**Reads of CS-TKA** (`GET /api/aircrafts/{id}` through the entry).

| Phase | Reads | Answers | p95 ms |
|---|---|---|---|
| steady | 20 | 200: 20 | 173 |
| fault | 30 | 200: 30 | 324 |
| recovery | 51 | 200: 51 | 300 |

**State after the run.**

- flights of the run in flight-ops: {'CONFIRMED': 757}
- decisions in the aircraft streams for them: {'AircraftReserved': 757}
- the invariants hold: no flight halfway, every CONFIRMED flight has its aircraft reserved, no reservation without a CONFIRMED flight, every 201 is CONFIRMED
- T3 commands of the run decided more than once by aircraft-maintenance (a repeated message): 0

**Evidence: Sagas that waited for an answer** (4 s or more; the first 10).

| Sent (UTC) | Aircraft | Answer | ms | Flight | Correlation id | Trace id |
|---|---|---|---|---|---|---|
| none | | | | | | |

**Evidence: Sagas not confirmed** (the first 10; trace id from the flight-ops logs, to open in Jaeger).

| Sent (UTC) | Aircraft | Answer | ms | Correlation id | Trace id | Message |
|---|---|---|---|---|---|---|
| none | | | | | | |

The requests and the reads of the run are beside this file; the runner keeps the containers' logs in target/experiments.
