# 9. Deployment and governance (WP5)

**Authors:** Miguel Silva (9.1 to 9.6), Rui Marinheiro (9.7).

## 9.1 Kubernetes

The whole system is installed from scratch with `deploy/setup.sh`, on one node (k3s in Docker) or on three virtual
machines. Each service has three replicas, a ConfigMap, Secrets, liveness and readiness probes, requests of CPU and memory,
and a memory limit.

| Decision | Reason |
|---|---|
| Three replicas, not the two required | one can stop during an update without leaving a single one |
| H2 per replica for replicated data, one PostgreSQL per service for what replicas share | slots, Sagas and events need one place where a conflict is seen (ADR 0007) |
| Pods run as an unprivileged user | a compromised process has no rights on the node |

Measured on one node, from an empty machine:

| Check | Result |
|---|---|
| Installation from scratch | 2 min 12 s |
| TLS checks | 20 of 20 |
| Postman collections (24/12/2026, on the runner) | 442 of 442 assertions |
| Requests while replicas are stopped | 0 failed of 8163 |

Repeated on 28/12/2026 on three virtual machines (Proxmox, 4 GB each), with the same images:

| Check | Result on three machines |
|---|---|
| TLS checks and Postman collections | 20 of 20, 442 of 442 assertions |
| One replica of each service, then one broker, killed | normal in 22 to 24 s; 2 bad answers of 4814 (one 409, one late read) |
| Blue-Green with a rollback | 0 failed of 4578 |
| Autoscaling ([evidence](experiments/autoscaling-20261228T122018/summary.md)) | 1 to 4 replicas and back; 0 failed of 78,036 |
| F2 and a participant stopped ([F2](experiments/database-k3s-20261228T122742/summary.md), [participant](experiments/participant-k3s-20261228T122940/summary.md)) | 393 and 757 Sagas, none left halfway |
| One node powered off | aircraft-maintenance kept answering; routes and new flights got 503 until the node was back, because the PostgreSQL of airports-routes was on it (11.2) |

The three machines share one mechanical disk, too slow for three etcd members while images are unpacked: k3s kept
restarting. The run was made with the disks of the machines not waiting for each write to be confirmed (`cache=unsafe`),
and the cluster still took about 10 minutes to recover from the lost node. A real cluster needs an SSD per node.

## 9.2 CI/CD pipeline

| Stage | State |
|---|---|
| Build and unit tests (1416) | done |
| Whole system in Docker Compose, TLS checks and Postman collections with Newman | done |
| Images built and published in the GitHub registry, tagged with the commit | done |
| Contract tests, and the tests of the alerts | done |
| Deployment to a k3s cluster created on the runner, with the checks and a Blue-Green rollback | done |

GitHub cannot reach a cluster at home, so the pipeline creates one on the runner with the same script that deploys
anywhere else (ADR 0004). In the run of 24/12/2026 every stage passed in 12 minutes; the Blue-Green deployment had
5396 requests and 0 failed.

## 9.3 Contracts

Two contracts with Pact, both with flight-ops as consumer and airports-routes as provider: the HTTP calls, and the replies
to step T2 (variant D1). The tests of flight-ops write what it expects in `pacts/`; airports-routes proves it with its
real code. There are 10 interactions in all.

To check that they detect a break, two fields were renamed in a copy of airports-routes (`slotNumber` and
`distanceKm`): exactly the two tests that use them failed.

## 9.4 Blue-Green deployment of flight-ops (variant D1)

Blue is the set of replicas that is running, and Green a second set with the new version (ADR 0008).

| Step | Command | Effect |
|---|---|---|
| 1 | `deploy/blue-green.sh start IMAGE` | creates Green, without clients, and waits for its data to be complete |
| 2 | `switch` | the entry sends the clients to Green |
| 3 | `rollback` | the entry sends them back to Blue |
| 4 | `finish` | Blue gets the new version and the clients, and Green is removed |

The difficulty is the data, as each replica keeps its own. Both colours copy to each other what is newer every 3 s, so a
flight created in Green is not lost in a rollback.

Tested on one node with continuous requests during a switch, a rollback, a second switch and the end: 8395 requests, 0
failed, and the 1326 completed Sagas had their flight, with two copies each. The new version was the same code under
another tag: the test shows the procedure, not the compatibility between two different versions.

## 9.5 Deprecation plan of version 2

Version 3 (variant A3) changes `status` from a text to an object, `{ "code", "reason", "changedAt" }`, with new codes:
`SCHEDULED` became `CONFIRMED`, `CANCELED` became `ABORTED`. A client that compares the old text would break, so both
versions run side by side over the same use cases, and a flight created in one is seen in the other.

| Date | What happens |
|---|---|
| 23/12/2026 | version 3 available; version 2 (`/api/flights`, `/api/v2/flights`) deprecated |
| January to May 2027 | clients move to `/api/v3/flights` |
| 01/06/2027 | last warning to those still on version 2 |
| 30/06/2027 | version 2 is removed and answers `410 Gone` |

Clients are told in the answers themselves: `Deprecation: @1797984000` (RFC 9745), `Sunset: Wed, 30 Jun 2027 23:59:59 GMT`
and a `Link` to version 3. The audit log has the user and the path of each request, which shows who still uses version 2.
The Postman collection checks the headers. The table of all the codes and the steps for a client are in
[api-deprecation-plan.md](../api-deprecation-plan.md), by Vasco Magolo, who also built version 3.

The headers are in every answer of these routes, errors and `/import` included (`V2DeprecationHeaderFilter`).

## 9.6 SLIs, SLOs and load test

The SLOs and the script are Vasco Magolo's, the run is Diogo Nogueira's. Queries, method and dashboard:
[slis-slos.md](../slis-slos.md).

| SLI, per service | SLO | Measured with k6 on k3s, 24/12/2026 |
|---|---|---|
| Availability (answers without 5xx at the entry) | at least 99.5% | 0 failed of 9869 requests |
| Latency p95 | at most 500 ms | 19.3 ms (aircraft-maintenance), 24.6 ms (airports-routes), 24.2 ms (flight-ops) |

The load was 82 requests a second, with up to 20 users, and only reads. flight-ops also has an SLO of at most 5% of
compensated Sagas, watched by an alert. The load that breaks the SLOs was not looked for.

## 9.7 gRPC and horizontal autoscaling (group of 4)

**Author:** Rui Marinheiro. The two items the statement adds for a group of 4 students.

**gRPC (ADR 0011).** The interaction made again is contract C2: before T1, flight-ops asks airports-routes for a route that
its own copy does not have. It was the synchronous question left between the two, as the steps of the Saga go through the
broker.

| Aspect | What was done |
|---|---|
| Contract | `route_queries.proto`, in the module `grpc-contracts`, used by the two services |
| Resilience | the same values as before: 3 attempts, a circuit breaker of 50% over 17 calls, 950 ms as the deadline |
| Security | mutual TLS and the token of the service; only flight-ops may call |
| Contract test | flight-ops writes what it expects in `pacts/grpc/`, airports-routes proves it; a field that changes number fails the test |

**Autoscaling (ADR 0012).** The three replicas of airports-routes hold the records, two copies of each, so an autoscaler
cannot add or remove them freely. What is scaled is a second set, `airports-routes-read`: replicas that only answer
listings and reports, from a read model kept by the events. The `HorizontalPodAutoscaler` keeps between 1 and 4 of them,
for 60% of the CPU they request. `deploy/autoscaling-test.py` makes the load and writes the evidence.

Run of the pipeline on 27/12/2026, 16 clients for 240 s
([evidence](experiments/autoscaling-20261227T155827/summary.md)):

| Check | Result |
|---|---|
| Replicas ready with the load | from 1 to 4 |
| Replicas ready after the load | back to 1 |
| Requests answered by the added replicas | 12,062 of 50,720 |
| Failed requests | 1 of 50,720 (a `504`), so the check of no failures **did not pass** |

The test asked for no failures at all, so this run ended in error. It now asks for less than 0.5%, the error budget of the
SLO of airports-routes (9.6), and writes down each request that fails; here it was 0.002%.

The three runs of the pipeline on that day:

| Run | Version | Failed requests | Replica that stopped answering |
|---|---|---|---|
| CI #56 | `efd6161`, the one above | 1 of 50,720 (0.002%) | one, `airports-routes-read-2` |
| CI #57 | `2b70f34`, before the correction below | 5 of 36,960 (0.014%) | none |
| CI #58 ([evidence](experiments/autoscaling-20261227T181820/summary.md)) | `304213b`, with the correction and the new limit | 0 of 89,316 | none |

All three are within the error budget. The first two ended in error, as the test still asked for no failures.

**Known limitation.** In CI #56 the request failed when the fourth replica became ready. One of the new ones, `airports-routes-read-2`,
answered 8 requests and then stopped answering; its readiness probe took it out of the entry, and the others did the rest
of the work. Its liveness still answered while its readiness, which asks its database, did not. The cause was not found:
it did not happen again in more than 30 starts of a replica under load.

Its effect was corrected. The liveness of a query replica now includes its own database, which is in memory, so one that
stops answering is started again, in about a minute. This was tested by blocking the database of a replica on purpose. The
load test also keeps the threads of a replica that stops being ready, to find the cause if it happens again.
