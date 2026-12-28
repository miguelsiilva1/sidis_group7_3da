# F2: the database of Aircraft & Maintenance unavailable during SFO Sagas

Run of `deploy/compose/experiment.py database --k3s` on 2026-12-28, on the k3s cluster: 4 clients sending SFO Sagas without pause for 90 s, each for its own aircraft (CS-TKA, CS-TKC) and day, and one read of CS-TKA per second.

**Hypothesis.** Without its database, aircraft-maintenance cannot decide T3 and answers it with an error; the orchestrator compensates T2 and T1, and the client gets a refusal (503) within the 5 s the orchestrator waits for T3, with no flight left PENDING. The readiness of the three replicas goes down (sharedStore), so the entry stops sending them requests: reading an aircraft is refused by the entry (503) while the database is down, and the pods are not restarted (liveness stays up). When the database is back, the replicas are ready again and new Sagas are confirmed without any action; no reservation is left without its confirmed flight.

**Fault.** kubectl scale statefulset/postgres-aircraft-maintenance --replicas=0 (the event store shared by the three replicas); --replicas=1 at the restore time.

**Timeline (UTC).**

- run started 2026-12-28T12:27:43.313Z
- fault injection started 2026-12-28T12:28:03.326Z (+20.0 s)
- fault injected 2026-12-28T12:28:03.653Z (+20.3 s)
- fault removal started 2026-12-28T12:28:33.323Z (+50.0 s)
- fault removed 2026-12-28T12:28:33.501Z (+50.2 s)
- traffic stopped 2026-12-28T12:29:14.611Z (+91.3 s)
- checked 2026-12-28T12:29:14.915Z (+91.6 s)

**Sagas by phase.**

| Phase | Sagas | Answers | p50 ms | p95 ms | max ms |
|---|---|---|---|---|---|
| steady | 147 | 201: 147 | 501 | 782 | 2769 |
| fault | 33 | 503: 33 | 4082 | 5069 | 5099 |
| recovery | 213 | 201: 207, 503: 6 | 564 | 1516 | 3819 |

**Reads of CS-TKA** (`GET /api/aircrafts/{id}` through the entry).

| Phase | Reads | Answers | p95 ms |
|---|---|---|---|
| steady | 20 | 200: 20 | 169 |
| fault | 30 | 200: 4, 503: 26 | 1044 |
| recovery | 39 | 200: 32, 503: 7 | 572 |

**State after the run.**

- flights of the run in flight-ops: {'CONFIRMED': 354, 'ABORTED': 39}
- decisions in the aircraft streams for them: {'AircraftReserved': 354, 'AircraftReleased': 39}
- the invariants hold: no flight halfway, every CONFIRMED flight has its aircraft reserved, no reservation without a CONFIRMED flight, every 201 is CONFIRMED
- T3 commands of the run decided more than once by aircraft-maintenance (a repeated message): 0

**Evidence: Sagas that waited for an answer** (4 s or more; the first 10).

| Sent (UTC) | Aircraft | Answer | ms | Flight | Correlation id | Trace id |
|---|---|---|---|---|---|---|
| 2026-12-28T12:28:10.056Z | CS-TKA | 503 | 4176 |  | `d5465506-63ad-4e7f-9aad-6508b3c89c64` | `1a1411f881f46fe4aa0d05b3289a87fe` |
| 2026-12-28T12:28:12.063Z | CS-TKC | 503 | 4435 |  | `f511774f-88e9-461e-9fa2-a43ca4c784a4` | `5b603986e3ee58876ee06bab189600a5` |
| 2026-12-28T12:28:12.313Z | CS-TKA | 503 | 4979 |  | `42730d64-ea58-42bd-abd4-ea47df52fe1b` | `d5e5cb1fe6f898fa566a588e5656d1e7` |
| 2026-12-28T12:28:13.117Z | CS-TKC | 503 | 4320 |  | `7fa1399e-9630-4d2d-a499-acdd366241da` | `2437a17302bfbf6d1c2fb6f02b7866fb` |
| 2026-12-28T12:28:14.232Z | CS-TKA | 503 | 4212 |  | `a99cc48d-0f37-4804-8bad-edf14d3b9a01` | `b9e0c6a33f60f08f687e9f8b60cefa22` |
| 2026-12-28T12:28:20.347Z | CS-TKA | 503 | 4201 |  | `5d1b9bb2-2caf-4487-b951-b47343491fe6` | `d1d43c10b51e351f25ce9f1a7bbdb0c2` |
| 2026-12-28T12:28:20.472Z | CS-TKC | 503 | 4244 |  | `e3551caa-6a71-4b5d-92d5-4c1a21c121d0` | `da7e30da93d4ab9bcc47a3e6296f9035` |
| 2026-12-28T12:28:21.360Z | CS-TKA | 503 | 4855 |  | `dd66912e-2d80-4617-a1b1-1a9b7c668d37` | `7838dd7f1c697eb4e5a7b5b46b3fbb84` |
| 2026-12-28T12:28:23.169Z | CS-TKC | 503 | 4658 |  | `b0ecf6b2-c42f-4139-babb-54ed6dd2cb00` | `1bbb73a4092244112912751f5c515120` |
| 2026-12-28T12:28:24.549Z | CS-TKA | 503 | 5060 |  | `be056f04-958e-4c8a-ad09-fea6d3f71b2f` | `873fb2373237e30369e67880d177c16b` |

**Evidence: Sagas not confirmed** (the first 10; trace id from the flight-ops logs, to open in Jaeger).

| Sent (UTC) | Aircraft | Answer | ms | Correlation id | Trace id | Message |
|---|---|---|---|---|---|---|
| 2026-12-28T12:28:03.563Z | CS-TKC | 503 | 2459 | `91989530-ba53-48cf-bb03-0982a4f2f30a` | `ed4bcd3937bcb1ba4891b34159828fce` | aircraft-maintenance is not available, try again. |
| 2026-12-28T12:28:03.569Z | CS-TKA | 503 | 2504 | `9bd14282-ae87-4386-acb2-3b26a31bb3d8` | `7e4291c40612d2584c0726cb4cff6c62` | aircraft-maintenance is not available, try again. |
| 2026-12-28T12:28:03.661Z | CS-TKC | 503 | 3413 | `062dade7-6489-4768-b8ac-fe6d4c8c1c9a` | `399ad7b7be1df0fd220723e5731b1211` | aircraft-maintenance is not available, try again. |
| 2026-12-28T12:28:03.686Z | CS-TKA | 503 | 2359 | `7563e9a2-1824-4721-915f-927d3a957d3e` | `36ab1b2fd707ceb9b7e5d7258367218b` | aircraft-maintenance is not available, try again. |
| 2026-12-28T12:28:06.022Z | CS-TKC | 503 | 3115 | `cb52ed1b-d83a-4b6e-ad1b-05efe2c12b3a` | `edfc5ab0089ec42e8d61b078a809b9e2` | aircraft-maintenance is not available, try again. |
| 2026-12-28T12:28:06.045Z | CS-TKA | 503 | 2973 | `ffed29dc-417a-48db-b306-7c90a373fd68` | `7acb182d15dc264d0303a5502851d8cf` | aircraft-maintenance is not available, try again. |
| 2026-12-28T12:28:06.073Z | CS-TKC | 503 | 3184 | `383ff275-9c05-4d67-bf13-7663d10618a4` | `5c15188a0ef569d5a20afdd36c3f13ea` | aircraft-maintenance is not available, try again. |
| 2026-12-28T12:28:07.074Z | CS-TKA | 503 | 2982 | `f5f768dd-f682-4a44-a63f-bbb74c654447` | `9d5d952845a427c5ef667927ad373af8` | aircraft-maintenance is not available, try again. |
| 2026-12-28T12:28:09.019Z | CS-TKC | 503 | 3044 | `8e8bf649-a14d-415a-b11b-e46c75d2a51b` | `35013fc49b17f42febd3a01a12786786` | aircraft-maintenance is not available, try again. |
| 2026-12-28T12:28:09.137Z | CS-TKA | 503 | 3175 | `70b0a246-e5d7-4fd3-a534-bc6ffc80887b` | `602f14fb047cd7797883ee8d171c912b` | aircraft-maintenance is not available, try again. |

The requests and the reads of the run are beside this file; the runner keeps the containers' logs in target/experiments.
