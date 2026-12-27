# 7. Observability (WP2)

**Authors:** Vasco Magolo (7.1), Diogo Nogueira (health checks, 7.2). The tools on k3s and the alerts are Miguel Silva's
([observability.md](../observability.md)).

## 7.1 Logs, metrics, traces, health and alerts

- **Structured JSON logs:** `FlexibleConsoleEncoder` in `common/src/main/resources/logback-spring.xml` delegates to Spring Boot's `StructuredLogEncoder` whenever `logging.structured.format.console` is set (`LOG_FORMAT=logstash` by default on all 3 services), outputting JSON to stdout with MDC fields (`traceId`, `spanId`, `nodeId`, `correlationId`, `sagaId`), shipped by Fluent Bit to Loki. When empty or `plain`, it falls back to the plain console pattern (used in unit tests).
- **Metrics (`/actuator/prometheus` on management port `9090`):**
  - `aisafe_saga_started_total`
  - `aisafe_saga_finished_total{outcome="completed"}` and `{outcome="compensated"}` (both registered at startup)
  - `aisafe_saga_duration_seconds` histogram
  - `resilience4j_circuitbreaker_state{name="airports-routes",state=...}`
  - Envoy request rate, error rate and p50/p95/p99 + RabbitMQ queue depths (already scraped in `deploy/observability/prometheus.yml`).
- **Distributed tracing:** `spring-boot-starter-opentelemetry` exports traces over OTLP HTTP via Spring Boot 4's `management.opentelemetry.tracing.export.otlp.endpoint` (`http://jaeger.observability:4318/v1/traces`). W3C `traceparent` propagates across HTTP calls, RabbitMQ (`spring.rabbitmq.template.observation-enabled=true`, `spring.rabbitmq.listener.simple.observation-enabled=true`, and `CommandBus`'s reply `RabbitTemplate`), and Resilience4j's `TimeLimiter` virtual thread via `ContextSnapshotFactory.getInstance().captureAll()` so **T2 (`slot.reserve`) stays inside the parent HTTP trace**. `NoiseFilteringObservationConfig` in `common` drops low-value spans (`tasks.scheduled.*`, `spring.scheduling.*`, `/readyz`, `/actuator/**`, `GET /internal/replicas/**`, and their servlet-context security spans), cutting idle Jaeger volume from about 68 to about 10 traces per second (85% less; about 33 min kept in memory).
- **Health checks** (Diogo Nogueira): liveness is the state of the application only, so a replica is not restarted because a database is down (restarting does not bring it back). Readiness (`/actuator/health/readiness`, and `/readyz` on the service port, which the Envoy entry checks every second) also includes the replica's H2 (`db`), the PostgreSQL its replicas share (`sharedStore`, `SharedStoreHealthIndicator`) and RabbitMQ (`rabbit`), as WP2 asks; without them Spring Boot puts only the application's state in readiness, which `ReadinessTest` showed (200 with the event store closed). A replica that cannot reach them leaves the entry until they are back.
- **Alerts (`deploy/observability/alerts.yml`):** `SagaCompensationRateHigh` (> 5% over 5m), `CircuitBreakerOpen` (> 1m, incl. `half_open`), `LatencyP95High` (p95 > 500 ms over 5m for 1m).

## 7.2 Dashboards, alerts and a complete trace

**Author:** Diogo Nogueira (the captures of the experiments of section 6.2, in the k3s cluster).

The dashboard `AISafe` (`deploy/observability/aisafe.json`, provisioned in Grafana) shows on one page the
firing alerts, the requests per second and the 5xx rate of each service, the p50, p95 and p99 latency of
each one against the 500 ms of the SLO, the Sagas ended and the share compensated over 5 minutes, the
circuit breakers not closed, the messages waiting in each queue, the replicas the entry sees as ready, and
the logs (Loki) that contain a trace id, Saga id or any text typed in its box; a `traceId` in a log line
opens the trace in Jaeger.

![The AISafe dashboard during F2 in k3s: alerts, requests, 5xx rate and latency](experiments/database-k3s-20261224T130116/grafana-1.jpg)

During F2 (above, 13:01:37 to 13:02:07 UTC) the 5xx rate of aircraft-maintenance and flight-ops rose and
the latency of both went above the 500 ms line; `LatencyP95High` and `SagaCompensationRateHigh` fired.
Below, the same run: the ready replicas of aircraft-maintenance went from 3 to 0 and back, and its
commands waited in their queue while the database was down.

![The AISafe dashboard during F2 in k3s: Sagas, queues and ready replicas](experiments/database-k3s-20261224T130116/grafana-2.jpg)

The trace below is one SFO Saga refused in F2, with its compensation, as one trace across the three
services (trace `16ee8065ebe60b9c73b7fe1ba10758b7`): the HTTP request to flight-ops, T2 sent to
airports-routes and received there, the T3 command received by `aircraft-maintenance-1` and failing after
1 s, the same command on `aircraft-maintenance-0`, and the compensation of T2 (`slot.release`) on
airports-routes, 13 spans in 2.2 s. The `traceparent` travels in the AMQP headers of each command, so the
consumers' spans are children of the orchestrator's.

![The trace of an SFO Saga refused in F2, with the compensation of T2, in Grafana's Jaeger view](experiments/database-k3s-20261224T130116/jaeger-saga-refused.jpg)
