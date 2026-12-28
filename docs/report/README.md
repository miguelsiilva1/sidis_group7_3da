# Technical report of Assignment 3 (group 7)

The sections follow the mandatory contents of the statement, in the order of the final PDF (at most 25 pages, annexes not
counted). Each one names its authors.

| | Section | Authors |
|---|---|---|
| 1 | [Group parameters and variants](01-parameters-and-variants.md) | Vasco |
| 2 | [C4, sequence and state machine of the SFO Saga, deployment view](02-architecture.md) | Vasco, Diogo |
| 3 | [SFO Saga: steps, recovery, isolation countermeasures, idempotency](03-sfo-saga.md) | Vasco, Diogo |
| 4 | [GAUM Saga (design)](04-gaum-saga.md) | Vasco, Diogo |
| 5 | [Event Sourcing and step T3](05-event-sourcing.md) | Diogo |
| 6 | [Resilience table, dead letters, the two failure experiments](06-resilience.md) | Vasco, Diogo |
| 7 | [Logs, metrics, dashboards, alerts, a complete trace](07-observability.md) | Vasco, Diogo |
| 8 | [Authentication, access-control matrix, certificates, accountability](08-security.md) | Miguel |
| 9 | [Kubernetes, CI/CD, contracts, Blue-Green, deprecation plan, SLOs and load test, gRPC and autoscaling](09-deployment-and-governance.md) | Miguel, Rui |
| 10 | [ISO/IEC 25010 evaluation](10-quality-evaluation.md) | Vasco |
| 11 | [Known limitations and improvements](11-known-limitations.md) | Diogo |

Annexes:

- [ADRs](../adr/README.md)
- OpenAPI: [airports-routes](../openapi/airports-routes.json), [aircraft-maintenance](../openapi/aircraft-maintenance.json),
  [flight-ops](../openapi/flight-ops.json)
- [E6, individual contributions](annex-e6-contributions.md)
- [E7, AI use declaration](annex-e7-ai-declaration.md)

Evidence of the runs (summaries, traces, dashboard captures): [experiments/](experiments/).
