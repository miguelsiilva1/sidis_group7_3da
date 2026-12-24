# F2: the database of Aircraft & Maintenance unavailable during SFO Sagas

Run of `deploy/compose/experiment.py database --k3s` on 2026-12-24, on the k3s cluster of one node: 4 clients sending SFO Sagas without pause for 90 s, each for its own aircraft (CS-TKA, CS-TKC) and day, and one read of CS-TKA per second.

**Hypothesis.** Without its database, aircraft-maintenance cannot decide T3 and answers it with an error; the orchestrator compensates T2 and T1, and the client gets a refusal (503) within the 5 s the orchestrator waits for T3, with no flight left PENDING. The readiness of the three replicas goes down (sharedStore), so the entry stops sending them requests: reading an aircraft is refused by the entry (503) while the database is down, and the pods are not restarted (liveness stays up). When the database is back, the replicas are ready again and new Sagas are confirmed without any action; no reservation is left without its confirmed flight.

**Fault.** kubectl scale statefulset/postgres-aircraft-maintenance --replicas=0 (the event store shared by the three replicas); --replicas=1 at the restore time.

**Timeline (UTC).**

- run started 2026-12-24T13:01:17.219Z
- fault injection started 2026-12-24T13:01:37.223Z (+20.0 s)
- fault injected 2026-12-24T13:01:37.367Z (+20.1 s)
- fault removal started 2026-12-24T13:02:07.220Z (+50.0 s)
- fault removed 2026-12-24T13:02:07.357Z (+50.1 s)
- traffic stopped 2026-12-24T13:02:48.287Z (+91.1 s)
- checked 2026-12-24T13:02:49.594Z (+92.4 s)

**Sagas by phase.**

| Phase | Sagas | Answers | p50 ms | p95 ms | max ms |
|---|---|---|---|---|---|
| steady | 306 | 201: 305, 503: 1 | 225 | 497 | 1228 |
| fault | 35 | 503: 35 | 3920 | 4945 | 5064 |
| recovery | 291 | 201: 288, 503: 3 | 459 | 1164 | 4163 |

**Reads of CS-TKA** (`GET /api/aircrafts/{id}` through the entry).

| Phase | Reads | Answers | p95 ms |
|---|---|---|---|
| steady | 20 | 200: 20 | 55 |
| fault | 30 | 200: 4, 503: 26 | 1016 |
| recovery | 41 | 200: 35, 503: 6 | 76 |

**State after the run.**

- flights of the run in flight-ops: {'CONFIRMED': 593, 'ABORTED': 39}
- decisions in the aircraft streams for them: {'AircraftReserved': 593, 'AircraftReleased': 39}
- the invariants hold: no flight halfway, every CONFIRMED flight has its aircraft reserved, no reservation without a CONFIRMED flight, every 201 is CONFIRMED
- T3 commands of the run decided more than once by aircraft-maintenance (a repeated message): 0

**Evidence: Sagas that waited for an answer** (4 s or more; the first 10).

| Sent (UTC) | Aircraft | Answer | ms | Flight | Correlation id | Trace id |
|---|---|---|---|---|---|---|
| 2026-12-24T13:01:43.644Z | CS-TKC | 503 | 4183 |  | `514d5dae-651a-4bb8-8e58-1a0bb15f0c35` | `fe4e58003236fba6f33f996f41c4e306` |
| 2026-12-24T13:01:44.534Z | CS-TKA | 503 | 4303 |  | `9a370b65-c415-4a5d-9534-142e5b6fe045` | `dcf0b405876c57d5bad62c74022898c5` |
| 2026-12-24T13:01:44.801Z | CS-TKC | 503 | 4770 |  | `b04c2339-37a2-4770-8a23-20c300ce1aae` | `6161975adaa6a70bc19ed90dfcab7f64` |
| 2026-12-24T13:01:45.540Z | CS-TKA | 503 | 4294 |  | `49596912-c389-46aa-b12d-6fd9ca35bc1d` | `b695fa216cf201cf7c019f811068eaa9` |
| 2026-12-24T13:01:51.857Z | CS-TKC | 503 | 4016 |  | `332b87be-2e87-4436-9b82-27b00a6573a5` | `3b9a1386fdd3e1bcc62e99661549657c` |
| 2026-12-24T13:01:52.717Z | CS-TKA | 503 | 4177 |  | `3c2abc3a-b8a2-441c-bc41-fcff386ac969` | `4760a85d13f4a322792d6fe36702c758` |
| 2026-12-24T13:01:53.879Z | CS-TKC | 503 | 4892 |  | `3927549b-51e5-4302-a409-369a99718411` | `a1fc4ddeeb9817d47e43a7ac22971ab4` |
| 2026-12-24T13:01:55.617Z | CS-TKA | 503 | 5064 |  | `a5d1c126-75f0-4b2e-9873-3d82539ff0cd` | `bff34fa4e351fae18ded3fce10df954e` |
| 2026-12-24T13:01:55.872Z | CS-TKC | 503 | 4895 |  | `b69d93b7-d253-4d31-adf6-8d0e399e49ee` | `a7a49992c6153efa93e8ea56f5cd94ae` |
| 2026-12-24T13:01:56.894Z | CS-TKA | 503 | 4903 |  | `bd8e4aaf-3341-434a-9527-186e0e8edb91` | `6cdf319d0748b90798217d552741b89c` |

**Evidence: Sagas not confirmed** (the first 10; trace id from the flight-ops logs, to open in Jaeger).

| Sent (UTC) | Aircraft | Answer | ms | Correlation id | Trace id | Message |
|---|---|---|---|---|---|---|
| 2026-12-24T13:01:37.216Z | CS-TKC | 503 | 1228 | `8e4a9cff-51c6-4956-a5fa-a9671935b394` | `054fff1f0fa2f07d8abdea4bb4d211e5` | aircraft-maintenance is not available, try again. |
| 2026-12-24T13:01:37.223Z | CS-TKA | 503 | 223 | `4c3ba1ac-b5aa-4605-8bbc-cd3164f5e914` | `4e2f22c71e816d9d9ba955fb8648a36b` | aircraft-maintenance is not available, try again. |
| 2026-12-24T13:01:37.271Z | CS-TKC | 503 | 231 | `1a078d08-e9c5-422e-bda7-02382b5dd88a` | `0dedf3cf21a296da7c764a5aeef7d767` | aircraft-maintenance is not available, try again. |
| 2026-12-24T13:01:37.330Z | CS-TKA | 503 | 1198 | `49847464-fd6c-42b5-b25a-dfbea57393ff` | `21565fbe6574c0322086a3197514e30e` | aircraft-maintenance is not available, try again. |
| 2026-12-24T13:01:37.446Z | CS-TKC | 503 | 3178 | `fb21815d-26de-4793-8595-08ce78d7422c` | `9d7790b0776e271f7b505ab292108192` | aircraft-maintenance is not available, try again. |
| 2026-12-24T13:01:37.502Z | CS-TKA | 503 | 3249 | `49d48187-9272-4edc-a6b9-01334eedd324` | `3d4f68b42900e8770de2e6816863ff9d` | aircraft-maintenance is not available, try again. |
| 2026-12-24T13:01:38.444Z | CS-TKC | 503 | 3082 | `bb6359a7-4bbb-41a9-b0b0-153c109e7bb4` | `63451777fcd0ca9975f6a5460ff0594a` | aircraft-maintenance is not available, try again. |
| 2026-12-24T13:01:38.529Z | CS-TKA | 503 | 3092 | `faae894c-8596-4917-bf96-c2e246701f1b` | `cc1a1fa85fcac2b8dc3e7926c9ee6b30` | aircraft-maintenance is not available, try again. |
| 2026-12-24T13:01:40.624Z | CS-TKC | 503 | 3020 | `0641c77a-6c2b-4d36-9f44-6df7f9e4b7f4` | `dc0937276cad2e789046473b176c97e4` | aircraft-maintenance is not available, try again. |
| 2026-12-24T13:01:40.751Z | CS-TKA | 503 | 3782 | `20564e4f-4855-4808-9642-e08ae5f06d5b` | `4ef9ef9765c6952f031ed2b6befb4f02` | aircraft-maintenance is not available, try again. |

The requests and the reads of the run are beside this file; the runner keeps the containers' logs in target/experiments.
