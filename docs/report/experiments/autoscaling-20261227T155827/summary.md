# Autoscaling of airports-routes, 2026-12-27 16:05

HorizontalPodAutoscaler `airports-routes-read`: 1 to 4 query replicas, 60% of the CPU they request. Load: 16 clients for 240 s.

| Check | Result |
|---|---|
| more replicas with the load: from 1 to 4 ready | yes |
| back to the minimum (1) without it | yes |
| the added replicas answered: 12062 of 50720 requests | yes |
| no request failed: 1 of 50720 | **NO** |

| Second | What happened |
|---:|---|
| 0 | quiet: 1 request/s, 1 query replicas |
| 32 | load: 16 clients without pause |
| 60 | the autoscaler wants 2 query replicas (before: 0; CPU 82% of the request) |
| 71 | the autoscaler wants 4 query replicas (before: 2; CPU 311% of the request) |
| 115 | ready: 2 query replicas (before: 1; CPU 131% of the request) |
| 127 | ready: 3 query replicas (before: 2; CPU 131% of the request) |
| 132 | ready: 4 query replicas (before: 3; CPU 124% of the request) |
| 149 | ready: 3 query replicas (before: 4; CPU 146% of the request) |
| 272 | the load stops |
| 357 | the autoscaler wants 3 query replicas (before: 4; CPU 5% of the request) |
| 373 | ready: 2 query replicas (before: 3; CPU 8% of the request) |
| 389 | the autoscaler wants 2 query replicas (before: 3; CPU 6% of the request) |
| 415 | the autoscaler wants 1 query replicas (before: 2; CPU 3% of the request) |
| 436 | ready: 1 query replicas (before: 2; CPU 4% of the request) |

| Phase | Ready replicas | Requests/s | p95 (median of the samples) | Failed |
|---|---|---:|---:|---:|
| quiet | 1 to 1 | 1.0 | 20 ms | 0 |
| load | 1 to 4 | 209.7 | 173 ms | 1 |
| after | 1 to 3 | 1.8 | 14 ms | 0 |

| Replica | Requests answered |
|---|---:|
| (none: refused or failed) | 1 |
| airports-routes-0 | 9664 |
| airports-routes-1 | 9665 |
| airports-routes-2 | 9663 |
| airports-routes-read-0 | 9665 |
| airports-routes-read-1 | 6271 |
| airports-routes-read-2 | 8 |
| airports-routes-read-3 | 5783 |

Failed requests (the first 20):

- 2026-12-27T16:00:39.119Z /api/routes/airport/OPO 504 
