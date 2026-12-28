# F2: the database of Aircraft & Maintenance unavailable during SFO Sagas

Run of `deploy/compose/experiment.py database` on 2026-12-23, in compose: 4 clients sending SFO Sagas without pause for 90 s, each for its own aircraft (CS-TKA, CS-TKC) and day, and one read of CS-TKA per second.

**Hypothesis.** Without its database, aircraft-maintenance cannot decide T3 and answers it with an error; the orchestrator compensates T2 and T1, and the client gets a refusal at once, with no flight left PENDING. The release of T3 that cannot be stored either is kept by flight-ops and sent again until it is. Reading an aircraft still answers, from the replica's projection. When the database is back, new Sagas are confirmed again without any action, and no reservation is left without its confirmed flight.

**Fault.** docker stop of postgres-aircraft-maintenance (the event store shared by the three replicas); docker start of it at the restore time.

**Timeline (UTC).**

- run started 2026-12-23T16:40:44.433Z
- fault injection started 2026-12-23T16:41:04.435Z (+20.0 s)
- fault injected 2026-12-23T16:41:04.650Z (+20.2 s)
- fault removal started 2026-12-23T16:41:34.433Z (+50.0 s)
- fault removed 2026-12-23T16:41:34.626Z (+50.2 s)
- traffic stopped 2026-12-23T16:42:14.967Z (+90.5 s)
- checked 2026-12-23T16:42:15.294Z (+90.9 s)

**Sagas by phase.**

| Phase | Sagas | Answers | p50 ms | p95 ms | max ms |
|---|---|---|---|---|---|
| steady | 452 | 201: 450, 503: 2 | 168 | 238 | 433 |
| fault | 35 | 503: 35 | 3995 | 5502 | 5931 |
| recovery | 686 | 201: 685, 503: 1 | 190 | 311 | 5007 |

**Reads of CS-TKA** (`GET /api/aircrafts/{id}` through the entry).

| Phase | Reads | Answers | p95 ms |
|---|---|---|---|
| steady | 20 | 200: 20 | 47 |
| fault | 30 | 200: 30 | 1023 |
| recovery | 40 | 200: 40 | 1016 |

**State after the run.**

- flights of the run in flight-ops: {'CONFIRMED': 1135, 'ABORTED': 38}
- decisions in the aircraft streams for them: {'AircraftReserved': 1135, 'AircraftReleased': 38}
- the invariants hold: no flight halfway, every CONFIRMED flight has its aircraft reserved, no reservation without a CONFIRMED flight, every 201 is CONFIRMED
- T3 commands of the run decided more than once by aircraft-maintenance (a repeated message): 0

**Evidence: Sagas that waited for an answer** (4 s or more; the first 10).

| Sent (UTC) | Aircraft | Answer | ms | Flight | Correlation id | Trace id |
|---|---|---|---|---|---|---|
| 2026-12-23T16:41:08.596Z | CS-TKC | 503 | 4041 |  | `db1b942a-1e70-4d51-88db-4ed0ac2eebc2` | `a76fa3f0f0ec7e78ebf1ee27df8e1dcc` |
| 2026-12-23T16:41:10.621Z | CS-TKA | 503 | 4038 |  | `26cdf26d-fe37-4f9a-9bf9-d470842465b9` | `7e806d244330c0785636a64786a06f7c` |
| 2026-12-23T16:41:10.687Z | CS-TKC | 503 | 4125 |  | `8bfabe6a-422a-472b-8b60-bf71eb40824c` | `0791f278c1c2ea0281f10a4dee7b4ae3` |
| 2026-12-23T16:41:11.695Z | CS-TKA | 503 | 4020 |  | `b02083ee-02a7-4c5a-a6c4-ed54b58ec421` | `9b75fc091de7a7dbc237ea4bd6e6a70b` |
| 2026-12-23T16:41:18.731Z | CS-TKA | 503 | 4113 |  | `ce035353-29ed-44f0-bcf4-379a2d6b5fc8` | `dbc0f67ef6a7331667c4109bd9d39e37` |
| 2026-12-23T16:41:18.813Z | CS-TKC | 503 | 4896 |  | `c40487f9-5e04-4871-a255-2a2ee12373b6` | `9a73b9250e8e3252d5f5c0bc24043330` |
| 2026-12-23T16:41:21.699Z | CS-TKA | 503 | 4073 |  | `5b5913a9-a9fd-45f2-b40a-2a5c49673170` | `6b9451c90f528d2b933007bb632b3150` |
| 2026-12-23T16:41:21.735Z | CS-TKC | 503 | 5029 |  | `862ed325-8e4a-4516-a978-596321d23128` | `10fd3ad94d6e27f5ae4da4045f3a5748` |
| 2026-12-23T16:41:22.844Z | CS-TKA | 503 | 4939 |  | `e4d122d5-0dab-427f-a548-b7b79899225a` | `3911ab7c3ab3eb6cf02fc8ab88169807` |
| 2026-12-23T16:41:23.710Z | CS-TKC | 503 | 4148 |  | `0079fba8-84be-425c-8147-4c5c1f315ebc` | `9a20a08167a5abf6e216e6989ca449e9` |

**Evidence: Sagas not confirmed** (the first 10; trace id from the flight-ops logs, to open in Jaeger).

| Sent (UTC) | Aircraft | Answer | ms | Correlation id | Trace id | Message |
|---|---|---|---|---|---|---|
| 2026-12-23T16:41:04.327Z | CS-TKA | 503 | 238 | `d526b87d-ebaa-4b67-ba4f-a32d9bd64cd9` | `522b796103d45c36ff595e960751ee0c` | aircraft-maintenance is not available, try again. |
| 2026-12-23T16:41:04.423Z | CS-TKC | 503 | 159 | `ea167139-fae1-41f4-a8c2-0b76044faea1` | `2600353a9e51fd53f5c3ea87d25ff7ae` | aircraft-maintenance is not available, try again. |
| 2026-12-23T16:41:04.447Z | CS-TKA | 503 | 1141 | `f8fa1a51-d6a3-4bc1-9913-c50af2fc59ac` | `11278d81a07cda9f498cca2c7017bd68` | aircraft-maintenance is not available, try again. |
| 2026-12-23T16:41:04.481Z | CS-TKC | 503 | 1111 | `89c0afff-36d5-4098-9896-98c3d469e05e` | `080bac954b82873e9799624495787741` | aircraft-maintenance is not available, try again. |
| 2026-12-23T16:41:04.565Z | CS-TKA | 503 | 3024 | `ea913c3a-2938-4e80-aa6c-18da93f7c4bd` | `94e6f2df82d877463e79ede0a049ec59` | aircraft-maintenance is not available, try again. |
| 2026-12-23T16:41:04.582Z | CS-TKC | 503 | 3090 | `1dffd97a-3506-4ed9-9ba7-5f9d8148325a` | `9cf9c001f7af5919f705120178ca18f1` | aircraft-maintenance is not available, try again. |
| 2026-12-23T16:41:05.587Z | CS-TKA | 503 | 3008 | `0b9dac79-7723-47e3-86c4-7faad224a1a4` | `8f31d2c32fd01122c5b0d05846401451` | aircraft-maintenance is not available, try again. |
| 2026-12-23T16:41:05.592Z | CS-TKC | 503 | 2108 | `ef8df062-8ce9-426b-8f91-d4e45e6a3304` | `b895634a9165d48e781175f1907f2d3e` | aircraft-maintenance is not available, try again. |
| 2026-12-23T16:41:07.589Z | CS-TKA | 503 | 3032 | `75f0cdf3-8e35-41e8-afe1-be90da8988c8` | `39444468184f5c0127cc44b8ffb3c734` | aircraft-maintenance is not available, try again. |
| 2026-12-23T16:41:07.672Z | CS-TKC | 503 | 3015 | `bc28af05-d076-42bf-aac7-152a539ad9ff` | `bbbc6bc8a49eb090693a87af07675984` | aircraft-maintenance is not available, try again. |

The requests and the reads of the run are beside this file; the runner keeps the containers' logs in target/experiments.
