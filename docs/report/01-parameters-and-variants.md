# 1. Group 7: parameters and variants (`G = 7`)

**Author:** Vasco Magolo.

| Parameter | Formula | Calculation | Value |
|---|---|---|---|
| Minimum turnaround (WP1 a, T3) | `(30 + G) min` | `30 + 7` | **37 min** |
| Snapshot interval (WP1 c) | `5 + (G mod 7)` | `5 + 0` | **5 events** |
| Retry max attempts (WP3) | `2 + (G mod 3)` | `2 + 1` | **3 attempts** |
| Circuit Breaker failure rate threshold (WP3) | `40 + 5 × (G mod 5) %` | `40 + 5 × 2` | **50%** |
| Circuit Breaker sliding window size (WP3) | `10 + G calls` | `10 + 7` | **17 calls** |
| Timeout (WP3) | `800 + 50 × (G mod 4) ms` | `800 + 50 × 3` | **950 ms** |

| Dimension | Calculation | Variant | Requirement |
|---|---|---|---|
| R (SFO business rule) | `7 mod 3 = 1` | **R1** | Max 4 flight operations per aircraft on the same UTC calendar day (rejected in T3) |
| A (API v3 breaking change) | `7 mod 4 = 3` | **A3** | `status` string replaced by `{ "code", "reason", "changedAt" }` with renamed codes |
| F (2nd failure experiment) | `7 mod 5 = 2` | **F2** | Unavailability of `aircraft-maintenance` database during SFO Sagas |
| D (Deployment & contracts) | `7 mod 2 = 1` | **D1** | Blue-Green deployment of `flight-ops`; Pact contract for `airports-routes` T2 replies |
| Q (Mandatory quality attrs) | `7 mod 4 = 3` | **Q3** | Security (accountability) and Performance efficiency (capacity) + 2 chosen |
