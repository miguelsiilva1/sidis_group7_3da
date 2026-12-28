# Autoscaling of airports-routes, 2026-12-28 12:27

HorizontalPodAutoscaler `airports-routes-read`: 1 to 4 query replicas, 60% of the CPU they request. Load: 16 clients for 240 s.

| Check | Result |
|---|---|
| more replicas with the load: from 1 to 4 ready | yes |
| back to the minimum (1) without it | yes |
| the added replicas answered: 23534 of 78036 requests | yes |
| failed requests below 0.5%: 0 of 78036 | yes |

| Second | What happened |
|---:|---|
| 0 | quiet: 1 request/s, 1 query replicas |
| 22 | load: 16 clients without pause |
| 28 | the autoscaler wants 1 query replicas (before: 0; CPU 14% of the request) |
| 46 | the autoscaler wants 2 query replicas (before: 1; CPU 88% of the request) |
| 58 | the autoscaler wants 4 query replicas (before: 2; CPU 237% of the request) |
| 82 | ready: 2 query replicas (before: 1; CPU 231% of the request) |
| 87 | ready: 3 query replicas (before: 2; CPU 157% of the request) |
| 93 | ready: 4 query replicas (before: 3; CPU 157% of the request) |
| 108 | ready: 3 query replicas (before: 4; CPU 149% of the request) |
| 180 | ready: 4 query replicas (before: 3; CPU 154% of the request) |
| 263 | the load stops |
| 343 | the autoscaler wants 3 query replicas (before: 4; CPU 4% of the request) |
| 364 | ready: 3 query replicas (before: 4; CPU 3% of the request) |
| 375 | the autoscaler wants 2 query replicas (before: 3; CPU 3% of the request) |
| 391 | ready: 2 query replicas (before: 3; CPU 3% of the request) |
| 408 | the autoscaler wants 1 query replicas (before: 2; CPU 4% of the request) |
| 424 | ready: 1 query replicas (before: 2; CPU 3% of the request) |

| Phase | Ready replicas | Requests/s | p95 (median of the samples) | Failed |
|---|---|---:|---:|---:|
| quiet | 1 to 1 | 0.9 | 185 ms | 0 |
| load | 1 to 4 | 321.8 | 145 ms | 0 |
| after | 1 to 4 | 2.8 | 29 ms | 0 |

| Replica | Requests answered |
|---|---:|
| airports-routes-0 | 13624 |
| airports-routes-1 | 13624 |
| airports-routes-2 | 13628 |
| airports-routes-read-0 | 13626 |
| airports-routes-read-1 | 9747 |
| airports-routes-read-2 | 9417 |
| airports-routes-read-3 | 4370 |

Stopped being ready during the load: airports-routes-read-3
