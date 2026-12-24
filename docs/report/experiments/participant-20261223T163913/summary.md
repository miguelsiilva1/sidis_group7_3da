# A participant instance stopped in the middle of SFO Sagas

Run of `deploy/compose/experiment.py participant` on 2026-12-23, in compose: 4 clients sending SFO Sagas without pause for 90 s, each for its own aircraft (CS-TKA, CS-TKC) and day, and one read of CS-TKA per second.

**Hypothesis.** The orchestrator gets no answer to that T3 in 5 s and sends it once more; another replica takes it and decides it on the aircraft's stream, so the Saga goes on, about 5 s late. When the stopped replica comes back (or the broker gives its command to another one), the first copy is decided again and changes nothing (idempotent). Every Saga ends CONFIRMED with its aircraft reserved, or ABORTED with it not reserved; none stays halfway, and the steady state comes back without any action.

**Fault.** docker pause of the replica aircraft-maintenance-1 (every process of it stopped, SIGSTOP), which takes the T3 commands with the two others: the command it had taken when it stopped stays with it, unanswered, in the middle of its Saga; docker unpause at the restore time.

**Timeline (UTC).**

- run started 2026-12-23T16:39:13.289Z
- fault injection started 2026-12-23T16:39:33.291Z (+20.0 s)
- fault injected 2026-12-23T16:39:33.335Z (+20.0 s)
- fault removal started 2026-12-23T16:40:03.289Z (+50.0 s)
- fault removed 2026-12-23T16:40:03.324Z (+50.0 s)
- traffic stopped 2026-12-23T16:40:43.514Z (+90.2 s)
- checked 2026-12-23T16:40:43.888Z (+90.6 s)

**Sagas by phase.**

| Phase | Sagas | Answers | p50 ms | p95 ms | max ms |
|---|---|---|---|---|---|
| steady | 561 | 201: 561 | 115 | 298 | 2128 |
| fault | 981 | 201: 981 | 110 | 144 | 5107 |
| recovery | 878 | 201: 878 | 150 | 216 | 5291 |

**Reads of CS-TKA** (`GET /api/aircrafts/{id}` through the entry).

| Phase | Reads | Answers | p95 ms |
|---|---|---|---|
| steady | 20 | 200: 20 | 196 |
| fault | 4 | 200: 4 | 27047 |
| recovery | 40 | 200: 40 | 44 |

**State after the run.**

- flights of the run in flight-ops: {'CONFIRMED': 2420}
- decisions in the aircraft streams for them: {'AircraftReserved': 2420}
- the invariants hold: no flight halfway, every CONFIRMED flight has its aircraft reserved, no reservation without a CONFIRMED flight, every 201 is CONFIRMED
- T3 commands of the run decided more than once by aircraft-maintenance (a repeated message): 1, e.g. flight 1901 SCHEDULED x2

**Evidence: Sagas that waited for an answer** (4 s or more; the first 10).

| Sent (UTC) | Aircraft | Answer | ms | Flight | Correlation id | Trace id |
|---|---|---|---|---|---|---|
| 2026-12-23T16:39:33.291Z | CS-TKC | 201 | 5107 | 1901 | `65ef8f9e-aabf-468f-b4aa-22dee299bade` | `1773c93ecf303a8c0448241ad50c2cd0` |
| 2026-12-23T16:40:28.954Z | CS-TKC | 201 | 5291 | 7421 | `68f085d6-c520-4b01-aa8b-09f5911107f8` | `3982ce3c4093029cc9a77d572ac4dfb7` |
| 2026-12-23T16:40:29.007Z | CS-TKC | 201 | 4369 | 7392 | `1683c09d-2cba-409d-ad82-5e9753b78c70` | `2381c499dc94a950a71bb13c71d95aa7` |

**Evidence: Sagas not confirmed** (the first 10; trace id from the flight-ops logs, to open in Jaeger).

| Sent (UTC) | Aircraft | Answer | ms | Correlation id | Trace id | Message |
|---|---|---|---|---|---|---|
| none | | | | | | |

The requests and the reads of the run are beside this file; the runner keeps the containers' logs in target/experiments.
