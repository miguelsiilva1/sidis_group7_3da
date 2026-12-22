# Observability

Metrics, logs, traces and alerts of AISafe on k3s (Assignment 3, WP2). The configuration is in `deploy/observability/`,
the pods in `deploy/manifests/observability.yaml`.

```bash
deploy/setup.sh observability                                          # after deploy/setup.sh; about 1 GB more of memory
NAMESPACE=observability deploy/secret.sh grafana admin-password        # user admin
```

Grafana is at `https://<node>:30447`, or `https://localhost:10447` with `CONFIG=deploy/config.laptop.sh`. It opens on the
AISafe dashboard.

| Signal | How it is collected | State |
|---|---|---|
| Request rate, error rate, p50, p95 and p99 per service | Prometheus reads them from the entry (Envoy), which every request passes through, from clients and between services | Done |
| Depth of each queue | Prometheus reads them from RabbitMQ (`/metrics/detailed`) | Done |
| Logs of every pod | Fluent Bit on each node sends them to Loki; the box at the top of the dashboard searches them by correlation id, trace id, Saga id or any text | Done |
| Sagas and circuit breakers | Prometheus asks each replica (`:9090/actuator/prometheus`) | The services do not publish them yet |
| Traces | Jaeger receives OTLP; in Loki, a line in JSON with a trace id links to its trace | The services do not send them yet |

## What the services have to provide

| What | Where or how |
|---|---|
| `/actuator/prometheus` on the management port (9090), open without a token | that port is not reachable from outside the cluster |
| `aisafe_saga_finished_total{outcome="completed"}` and `{outcome="compensated"}` | a Micrometer counter `aisafe.saga.finished`, with both outcomes created at the start, so that the first compensation counts |
| `resilience4j_circuitbreaker_state{name,state}` | the standard binding of `resilience4j-micrometer` |
| Traces | OTLP over HTTP to `http://jaeger.observability:4318/v1/traces` |
| Logs in JSON | on the standard output, with the trace id and the Saga id |

## Alerts

`deploy/observability/alerts.yml`, tested by `alerts.test.yml` in the CI. Prometheus evaluates them and the dashboard shows
them; nobody is notified by message.

| Alert | Condition |
|---|---|
| `SagaCompensationRateHigh` | more than 5% of the Sagas that ended in the last 5 minutes were compensated |
| `CircuitBreakerOpen` | a circuit breaker has not closed for 1 minute. Half-open counts as not closed: otherwise each attempt to recover would start the minute again |
| `LatencyP95High` | the p95 of a service, over 5 minutes, is above 500 ms for 1 minute |

## Access

Grafana is the only tool open to outside, with a login. Prometheus, Loki and Jaeger have no login, so network policies let
in only who needs them: Grafana, Fluent Bit (Loki) and the three services (the traces, in Jaeger). The metrics of the
entry and of RabbitMQ are read with mutual TLS. Prometheus has a certificate that is only a client's, and Grafana one that is
only a server's.

## Limits

- With 8 GB for Docker, one computer has no memory for these tools and a Blue-Green deployment at the same time.
- One replica of each tool, and their data is lost with their pods. AISafe does not depend on them.
- Envoy's percentiles are interpolated between fixed limits (100, 250, 500, 1000 ms...), so they are approximate. 500 ms, the
  limit of the alert, is one of those limits.
