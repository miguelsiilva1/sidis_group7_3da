# Postman: distributed tests

`aisafe-distributed.postman_collection.json` tests the distributed AISafe end to end, against the
cluster built by `deploy/setup.sh`: 86 requests, 195 checks. The collection of the monolith is in
[`docs_monolith/postman/`](../../docs_monolith/postman/psoft.postman_collection.json), kept for reference.

| Folder                          | What it shows                                                                                                                                                                                                                                                                                                                                                                  |
| ------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| 0. Setup                        | One login per role (at Keycloak), and the 3 replicas of each service ready                                                                                                                                                                                                                                                                                  |
| 1. Local access                 | Data held by the replica asked is answered by it, without asking its peers                                                                                                                                                                                                                                                                                                     |
| 2. Forwarding between replicas  | An aircraft and a route created on replica 0, read on replicas 1 and 2: the aircraft from the event store they share (ADR 0009), the route from the copy on replica 1 and forwarded by replica 2 (`X-Data-Node` names the replica that held it); an unknown aircraft or route gives 404 after asking every peer                                                                                                                                                     |
| 3. Aggregation                  | The list holds the records of every replica; lists and reports (including route popularity, US214, which counts the flight copies of every replica) give the same data on the 3 replicas                                                                                                                                                                                       |
| 4. Catalogs                     | An aircraft model created on replica 2, and an airport created on replica 1, are held by the other replicas too                                                                                                                                                                                                                                                                |
| 5. Between services             | airports-routes asks aircraft-maintenance whether a model (C3) or an aircraft (C1) exists, and for the fuel consumption of an aircraft (US227, C1)                                                                                                                                                                                                                             |
| 6. Flights: the scheduling Saga | One flight scheduled on each flight-ops replica (the Saga: route C2, aircraft C1, overlaps on every replica, copies C4 and C5); every replica lists all three; an overlapping flight held by another replica gives 409, an unknown aircraft or route 404; aircraft-maintenance (the aircraft cannot be deleted) and airports-routes (the route's flight count) hold the copies |
| 7. Access control               | A role that may not do something gets 403; so does a request without a token; through the virtual IPs, `/internal/**` and the database console answer 404                                                                                                                                                                                                                      |
| 8. Failures                     | With a replica of each service down, the same data is still answered by the others                                                                                                                                                                                                                                                                                             |
| 9. Cleanup                      | Deletes what the run created (through replicas that forward the deletion), so it can run again. The aircraft of folder 6 stays: flights cannot be canceled through the API, and an aircraft with flights cannot be deleted                                                                                                                                                     |

Every response says which replica answered (`X-Node-Id`), and, when forwarded, which replica held
the data (`X-Data-Node`). Peers that did not answer are listed in `X-Unreachable-Peers`. The run
prints these headers in the console.

## Running it

`deploy/test.sh` runs every collection against the cluster, with its addresses and passwords. By hand:
the virtual IPs answer only with HTTPS, with a certificate of the group's CA (`deploy/entry.crt`, saved by
`deploy/setup.sh`); the node ports of single replicas also ask the client for one (`deploy/pki/out/postman.crt`
and `.key`).

**Postman:** import both files, select the environment "AISafe k3s", and run the collection (or
the folders in order). With a cluster other than the reference one, set `node` (any node's IP) and
the virtual IPs in the environment to the values of `deploy/config.sh`. To trust the certificate:
Settings → Certificates → CA certificates, select `deploy/entry.crt`; and add `postman.crt` and `postman.key` as
the client certificate of the node.

**Command line** ([newman](https://www.npmjs.com/package/newman)):

```sh
newman run docs/postman/aisafe-distributed.postman_collection.json \
  -e docs/postman/aisafe-k3s.postman_environment.json --ssl-extra-ca-certs deploy/entry.crt \
  --ssl-client-cert deploy/pki/out/postman.crt --ssl-client-key deploy/pki/out/postman.key
```

The commands below need the same two `--ssl-client-` options.

**Folder 8 with a replica really down:** run folders 0, 2 and 6, stop a replica, then run folder 8
(and folder 9 once it is back). In Postman, the environment keeps the values between runs; with
newman, pass them on with `--export-environment`:

```sh
newman run docs/postman/aisafe-distributed.postman_collection.json -e docs/postman/aisafe-k3s.postman_environment.json \
  --ssl-extra-ca-certs deploy/entry.crt --folder "0. Setup: logins and every replica ready" --folder "2. Forwarding between replicas (peer-to-peer)" \
  --folder "6. Flights: the scheduling Saga (flight-ops)" --export-environment /tmp/aisafe-env.json
kubectl -n aisafe delete pod aircraft-maintenance-1 airports-routes-1 flight-ops-1 --grace-period=0 --force
newman run docs/postman/aisafe-distributed.postman_collection.json -e /tmp/aisafe-env.json \
  --ssl-extra-ca-certs deploy/entry.crt --folder "8. Failures: with a replica down"
```

## Assignment 2: messaging and CQRS on the cluster

`aisafe-a2.postman_collection.json` tests Assignment 2 against the cluster (environment "AISafe k3s",
which also has `rabbit_vip`): 36 requests, 92 checks. It reads the queues through the RabbitMQ
management API (HTTPS on `rabbit_vip`, the same certificate) as the user `postman`, which may only
create queues named `postman.*` and bind them to the events of the services.

| Folder                                  | What it shows                                                                                                                                                                                                                                                                                                                       |
| --------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 0. Setup                                | Logins; the management API as `postman`; a test queue `postman.events` bound to `aircraft.*` (aircraft-maintenance), `flightcopy.*` (airports-routes) and `flight.*` (flight-ops), playing another service                                                                                                                                                   |
| 1. The broker                           | The read-model queues of three replicas and the command queues of aircraft-maintenance (C4) and airports-routes (C5): quorum queues, with a dead-letter exchange, taken by their replicas                                                                                                                                           |
| 2. Command, then event, then read model | An aircraft created on aircraft-maintenance-1 goes to the event store, whose projection publishes `aircraft.created` (with the aircraft and its stamp); aircraft-maintenance-0 reads it from the store, not forwarded, and all three replicas list it (with its status), from their read models                                                        |
| 3. Between services over AMQP           | airports-routes finds the routes compatible with the new aircraft (US203) from its copy of the fleet, without C1; flight-ops schedules a flight with it (the Saga, with C4 and C5 as commands through the broker); airports-routes publishes `flightcopy.created` and counts the flight; flight-ops publishes `flight.created` (PENDING) and `flight.updated` (SCHEDULED), and all three of its replicas list the flight from their read models; the aircraft cannot be deleted (C4 stored) |
| 4. A change travels to every copy       | The aircraft goes under maintenance on aircraft-maintenance-2: `aircraft.updated` arrives, replica 0 lists it as `UNDER_MAINTENANCE`, and flight-ops refuses a new flight with it (409)                                                                                                                                             |
| 6. Cleanup                              | Deletes the test queue (the aircraft stays: it has a flight)                                                                                                                                                                                                                                                                        |

The password of `postman` is in the cluster's Secret, never in the repository: give it to newman
(or set `postman_password` in the Postman environment) from a computer with access to a node:

```sh
newman run docs/postman/aisafe-a2.postman_collection.json -e docs/postman/aisafe-k3s.postman_environment.json \
  --ssl-extra-ca-certs deploy/entry.crt --env-var "postman_password=$(ssh sidis@192.168.124.43 \
  "sudo k3s kubectl -n aisafe get secret aisafe-rabbitmq -o go-template='{{index .data \"postman-password\"}}'" | base64 -d)"
```

The Assignment 1 collection runs unchanged against the cluster with events on (86 requests, 199
checks): the external API did not change.

## Assignment 2: airports-routes events, locally

`aisafe-events.postman_collection.json` tests the events airports-routes publishes on RabbitMQ and
its read model (CQRS) of routes, airports and flight copies: 45 requests, 103 checks. It runs against
the local environment (`aisafe-local.postman_environment.json`).

| Folder                                | What it shows                                                                                                                           |
| ------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------- |
| 0. Setup                              | Logins, the 3 replicas ready, the exchange `airports-routes.events` and one read-model queue per replica, each with its consumer        |
| 1. Prepare                            | A test queue bound to the exchange with `route.*`, `airport.*` and `flightcopy.*`, playing another service interested in these events   |
| 2. Command, then event                | Creating a route on replica 1 (HTTP) publishes `route.created`, with the route, its version and the stamp of the change                 |
| 3. Read model (CQRS)                  | The 3 replicas list the new route from their own read model, also replica 0, which holds no copy of it                                  |
| 4. Flight copies and route popularity | A copy of a flight (C5) publishes `flightcopy.created`; the route's popularity (US214) grows by one on the 3 replicas                   |
| 5. Airports                           | Registering an airport publishes `airport.created`; the airport search of replicas 0 and 2 finds it in the read model                   |
| 6. Update                             | The route's details give its version; deactivating it with that `If-Match` publishes `route.updated`; the read models show it inactive  |
| 7. Delete                             | Deleting the route and the airport through replica 0 publishes `route.deleted` and `airport.deleted`; no read model lists them any more |
| 8. Cleanup                            | Deletes the test queue                                                                                                                  |

The queues are read through the RabbitMQ management API (HTTP), since Postman does not speak AMQP.

**Running it:** the local environment below.

## Assignment 3: everything on this computer, with TLS

[`deploy/compose/`](../../deploy/compose/) starts three replicas of each service, Keycloak and RabbitMQ,
with mutual TLS. It needs Docker (about 5 GB of memory), openssl and Node.js:

```sh
deploy/compose/up.sh      # certificates, secrets, images, containers
deploy/compose/test.sh    # the TLS checks and the five collections, with newman
deploy/compose/down.sh
```

`aisafe-a3-security.postman_collection.json` (26 requests, 30 checks) tests the tokens and roles:

| Folder | What it shows |
|---|---|
| 0. Tokens issued by Keycloak | Logins; the token of the service flight-ops (Client Credentials), its role and audience; a wrong secret is refused |
| 1. Every service validates the token by itself | No token, a changed token and an unsigned one are refused; the three services accept Keycloak's |
| 2. Roles of Assignment 3 (airports-routes) | AUDITOR only reads, FLIGHT_PLANNER does what ATCC does, MAINTENANCE_ENGINEER has no access |
| 2b. Roles of Assignment 3 (aircraft-maintenance) | AUDITOR reads the event history of an aircraft and registers nothing, MAINTENANCE_ENGINEER reads the maintenance due, FLIGHT_PLANNER reads the fleet but not the history |
| 3. Internal routes | An administrator gets 403 where the service flight-ops gets 200; through the entry they do not exist |

`aisafe-a3-saga.postman_collection.json` tests the SFO Saga of Assignment 3. Each run takes a new day
of 2028, so it can be run again on the same environment:

| Folder | What it shows |
|---|---|
| 0. Setup | The logins of FLIGHT_PLANNER and AUDITOR |
| 1. SFO Saga - Success | A flight scheduled through API v3 (`CONFIRMED`); API v2 lists it with the `Deprecation` and `Sunset` headers |
| 2. Isolation & Compensation | An overlapping window on the same aircraft gives 409; an unknown route is refused |
| 3. Variant R1 | Four flights of one aircraft on one UTC day are confirmed. The fifth is refused in T3 by aircraft-maintenance (409), which keeps the refusal in the aircraft's stream with its reason and `service:flight-ops` as the principal, and the Saga compensates: the fifth flight is `ABORTED`, the other four stay `CONFIRMED` |
| 4. Observability Metrics | The Saga and circuit breaker metrics of Prometheus. Only in k3s: without `fo_mgmt` (compose) the request is skipped |

In Postman, import `aisafe-local.postman_environment.json`, trust `deploy/pki/out/ca.crt` (Settings →
Certificates), add `postman.crt` and `postman.key` of the same folder as the client certificate of `localhost`, and fill the secret variables with the values of `deploy/compose/.run/secrets.env`. All the
collections log in at Keycloak (`auth`), with the passwords in `users_password` and `admin_password`.
