# Autoscaling of airports-routes, 2026-12-27 18:25

HorizontalPodAutoscaler `airports-routes-read`: 1 to 4 query replicas, 60% of the CPU they request. Load: 16 clients for 240 s.

| Check | Result |
|---|---|
| more replicas with the load: from 1 to 4 ready | yes |
| back to the minimum (1) without it | yes |
| the added replicas answered: 29517 of 89316 requests | yes |
| failed requests below 0.5%: 0 of 89316 | yes |

| Second | What happened |
|---:|---|
| 0 | quiet: 1 request/s, 1 query replicas |
| 31 | the autoscaler wants 1 query replicas (before: 0; CPU 18% of the request) |
| 31 | load: 16 clients without pause |
| 65 | the autoscaler wants 3 query replicas (before: 1; CPU 323% of the request) |
| 76 | the autoscaler wants 4 query replicas (before: 3; CPU 262% of the request) |
| 99 | ready: 3 query replicas (before: 1; CPU 173% of the request) |
| 110 | ready: 4 query replicas (before: 3; CPU 140% of the request) |
| 274 | the load stops |
| 362 | the autoscaler wants 3 query replicas (before: 4; CPU 3% of the request) |
| 377 | ready: 3 query replicas (before: 4; CPU 3% of the request) |
| 393 | the autoscaler wants 2 query replicas (before: 3; CPU 3% of the request) |
| 409 | ready: 2 query replicas (before: 3; CPU 4% of the request) |
| 424 | the autoscaler wants 1 query replicas (before: 2; CPU 4% of the request) |
| 440 | ready: 1 query replicas (before: 2; CPU 3% of the request) |

| Phase | Ready replicas | Requests/s | p95 (median of the samples) | Failed |
|---|---|---:|---:|---:|
| quiet | 1 to 1 | 1.0 | 18 ms | 0 |
| load | 1 to 4 | 367.6 | 98 ms | 0 |
| after | 1 to 4 | 2.1 | 10 ms | 0 |

| Replica | Requests answered |
|---|---:|
| airports-routes-0 | 14950 |
| airports-routes-1 | 14950 |
| airports-routes-2 | 14947 |
| airports-routes-read-0 | 14952 |
| airports-routes-read-1 | 10021 |
| airports-routes-read-2 | 10042 |
| airports-routes-read-3 | 9454 |
