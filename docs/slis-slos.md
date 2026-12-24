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

## Load Test Results

**Author:** Diogo Nogueira (the run; the script and the SLOs are Vasco Magolo's).

Run on 24 December 2026, 13:42:12 to 13:44:12 UTC, against the k3s cluster of
`CONFIG=deploy/config.laptop.sh deploy/setup.sh` (one node, three replicas of each service behind Envoy,
built from scratch, after `deploy/test.sh` passed), with the command above and k6 2.4.0. The output and the
summary are in `docs/report/experiments/load-k6-k3s-20261224T134212/`.

| Measure | Result | SLO | Met |
|---|---|---|---|
| Requests | 9869 in 2 min, 82 per second at up to 20 virtual users | | |
| Latency p95, all requests (k6) | 21.0 ms (median 8.9 ms, max 137.5 ms) | <= 500 ms | yes |
| Failed requests (k6) | 0 of 9869 (0.00%) | < 0.5% | yes |
| Checks (status 200, v2 `Deprecation` and `Sunset`) | 14803 of 14803 | | yes |
| Latency p95 per service at 13:44 (Prometheus, `aisafe:request_duration_ms:p95_5m`) | aircraft-maintenance 19.3 ms, airports-routes 24.6 ms, flight-ops 24.2 ms | <= 500 ms | yes |
| 5xx at the entry (Prometheus, Envoy) | 0 for each service | availability >= 99.5% | yes |

Independently re-run on the updated cluster with `grafana/k6` (`--network host`, `SSL_CERT_FILE=deploy/entry.crt`)
on 24 December 2026: **9,589 requests** (**79.71 req/s**), **0.00% errors**, **p95 = 24.91 ms** (avg 14.44 ms,
median 12.44 ms, max 226.16 ms), **14,383 / 14,383 checks passed** (incl. RFC 9745 `Deprecation` and `Sunset`
headers on v2 via `V2DeprecationHeaderFilter`).

The script reads only (flights v3 and v2, routes, aircraft). The capacity for writes is measured by the
steady state of the failure experiments (report section 6.2): 4 clients without pause gave about 27 SFO
Sagas a second with p95 0.26 s in the same cluster, each Saga a flight, T2, T3 and their messages. Neither
run reached a limit of the laptop: the load that breaks the SLOs was not looked for.

![The AISafe dashboard during the load test: requests per second and latency of each service](report/experiments/load-k6-k3s-20261224T134212/grafana.jpg)

The dashboard shows the requests rising to about 60 a second on flight-ops and 30 on each of the other
two, no 5xx, and the p95 of each service around 20 ms; the higher latency before 13:42:40 is the tail of
`deploy/test.sh`, which ran just before and is still in the 5 minute window.
