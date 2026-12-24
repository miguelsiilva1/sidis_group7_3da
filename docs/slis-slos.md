# SLIs, SLOs and Load Test (WP5)

## Service Level Indicators (SLIs) & Objectives (SLOs)

Measured continuously by Prometheus (`deploy/observability/prometheus.yml`) over a rolling 30-day
window (and evaluated over 5-minute windows during load tests and alerts):

| Service | SLI (Prometheus Query) | SLO Target | Alert / Error Budget |
|---|---|---|---|
| `aircraft-maintenance` | Availability: `1 - rate(envoy_http_downstream_rq_xx{envoy_http_conn_manager_prefix="aircraft-maintenance",envoy_response_code_class="5"}[5m]) / rate(envoy_http_downstream_rq_total{envoy_http_conn_manager_prefix="aircraft-maintenance"}[5m])` | **>= 99.5%** | 0.5% error budget |
| `aircraft-maintenance` | Latency p95: `aisafe:request_duration_ms:p95_5m` | **<= 500 ms** | `LatencyP95High` alert (`> 500 ms` for 1m) |
| `airports-routes` | Availability (5xx ratio at Envoy) | **>= 99.5%** | 0.5% error budget |
| `airports-routes` | Latency p95: `aisafe:request_duration_ms:p95_5m` | **<= 500 ms** | `LatencyP95High` alert (`> 500 ms` for 1m) |
| `flight-ops` | Availability (5xx ratio at Envoy) | **>= 99.5%** | 0.5% error budget |
| `flight-ops` | Latency p95: `aisafe:request_duration_ms:p95_5m` | **<= 500 ms** | `LatencyP95High` alert (`> 500 ms` for 1m) |
| `flight-ops` (SFO Saga) | Compensation rate: `sum(increase(aisafe_saga_finished_total{outcome="compensated"}[5m])) / sum(increase(aisafe_saga_finished_total[5m]))` | **<= 5%** | `SagaCompensationRateHigh` alert (`> 5%`) |
| `flight-ops` (Resilience) | Circuit breaker open time: `resilience4j_circuitbreaker_state{state=~"open|half_open"}` | **0m** sustained > 1m | `CircuitBreakerOpen` alert (`> 0` for 1m) |

## Load Test Script

[`scripts/load-test-sli.js`](../scripts/load-test-sli.js) uses [k6](https://k6.io/) to exercise:
1. Read traffic (`GET /api/v3/flights?aircraftId=...`) on `flight-ops` — verifies p95 <= 500 ms and error rate < 0.5%.
2. Read traffic on `airports-routes` and `aircraft-maintenance` — verifies p95 <= 500 ms and availability >= 99.5%.
3. Verifies `/api/v2/flights` deprecation headers (`Deprecation`, `Sunset`).

### Running the load test

```bash
# Against the local Compose/k3s entry (with CA certificate):
SSL_CERT_FILE=deploy/pki/out/ca.crt \
k6 run \
  -e AUTH_URL=https://localhost:10445/realms/aisafe/protocol/openid-connect/token \
  -e FLIGHT_OPS_URL=https://localhost:10443 \
  -e AIRPORTS_ROUTES_URL=https://localhost:10442 \
  -e AIRCRAFT_MAINTENANCE_URL=https://localhost:10441 \
  -e PASSWORD="$AISAFE_USERS_PASSWORD" \
  scripts/load-test-sli.js
```

## Measured Load Test Results (k3s, 2026-12-24)

Executed with `grafana/k6` (`--network host`, `SSL_CERT_FILE=deploy/entry.crt`) against the local
k3s cluster (`CONFIG=deploy/config.laptop.sh`): ramping 10 → 20 VUs over 2 minutes (`CS-TKA`).

| Metric | Measured Value | SLO Threshold | Status |
|---|---|---|---|
| Total requests | **9,589** (**79.71 req/s**) | — | — |
| Checks passed | **14,383 / 14,383 (100.00%)** | 100% | PASS |
| Error rate (`http_req_failed`) | **0.00%** (0 / 9,589) | `< 0.5%` | PASS |
| Latency avg / median (`p50`) | **14.44 ms** / **12.44 ms** | — | — |
| Latency `p90` / **`p95`** / max | **21.41 ms** / **24.91 ms** / **226.16 ms** | `p95 < 500 ms` | PASS |
| RFC 9745 `Deprecation` & `Sunset` headers on v2 | **100%** verified | present | PASS |
| Completed iterations | **2,397** (19.93/s) | — | — |
