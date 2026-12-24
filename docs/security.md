# Security (Assignment 3, WP4)

## Tokens

Keycloak (realm `aisafe`, [`deploy/keycloak/`](../deploy/keycloak/)) issues every token. Each service
validates it by itself, without calling Keycloak: RS256 signature (public keys fetched once and
cached), issuer, audience (`aisafe`) and expiration (15 min). A token that fails any of these is
treated as no token: 403. A replica that has not been able to fetch the keys yet (Keycloak down when it
started) cannot tell, and answers 503 with `Retry-After`; the entry then tries another replica.

| Who | Grant | Client | Token |
|---|---|---|---|
| A user (Postman, Newman) | password | `aisafe-cli`, public | the user's roles |
| A service, on its own behalf | client credentials | one per service, with its secret | role `SERVICE`, user `service:<client>` |

The password grant is there because the clients are test tools without a browser. A web or mobile
client would use Authorization Code with PKCE.

`ServiceTokens` (common) keeps the service token and renews it when a fifth of its life is left. If
Keycloak is down at that moment, the current token is used until it ends.

## Which token in each interaction

| Interaction | Token | Why |
|---|---|---|
| Client → any service (`/api/**`) | user | roles decide |
| Replica → replica, a client's request that another replica holds | user, passed on | it is the same request to the same service: the same role rules must apply, and the audit trail keeps the user |
| Replica → replica, `/internal/**` (replication, recovery, read model, lookups) | service | the replica acts for itself; often there is no user (startup, scheduled, commands) |
| flight-ops → airports-routes and aircraft-maintenance, airports-routes → aircraft-maintenance, over HTTP (`/internal/**`) | service | the user was authorised where they called; the other service only has to know which service asks |
| Commands and events over RabbitMQ | none: the RabbitMQ user of the service, and its certificate | the broker authenticates each service, and permissions limit it to its own exchange and queues; the commands of steps T2 (`slot.reserve`, `slot.release`), T3 and C5 (`flightcopy.record`) are refused unless the broker confirms (`user_id`) that flight-ops sent them |

`/internal/**` takes only the role `SERVICE`: a user's token, even an administrator's, gets 403. See
[ADR 0005](adr/0005-service-token-or-user-token.md). `PUT /internal/flights/*` (the copy of a flight, contracts C4
and C5) takes only the token of flight-ops, as the same command over RabbitMQ: another service gets 403. `/internal/replicas/**`
(replication) takes only the token of the service itself, so one service cannot write into the replicas of another.

## Encryption in transit

[`deploy/pki/make-certs.sh`](../deploy/pki/make-certs.sh) makes the group's CA (RSA 4096, SHA-256) and a
certificate per component, valid for its names in the cluster, as server and as client. With the
Spring profile `tls` (`application-tls.properties` in common):

- a service only accepts connections with a certificate of that CA (`server.ssl.client-auth=need`);
- as a client it shows its own, and checks the CA and the name of the server;
- RabbitMQ listens only on 5671 (TLS) and also asks for a certificate;
- each PostgreSQL has a certificate, which its service checks (`sslmode=verify-full`);
- health is also on port 9090, in plain HTTP and with nothing else, for the probes of Kubernetes.

Clients do not need a certificate: they talk to the entry, which has one, and to Keycloak. The entry answers
404 for `/internal/**` on a connection without a certificate. The ports of single replicas (308xx), for the tests,
only accept clients with a certificate of the CA (`postman`). `deploy/test.sh tls` checks all this on the
cluster. See
[ADR 0006](adr/0006-mutual-tls.md).

## Secrets

Nothing secret has a default: a service without `OAUTH2_*` or `JWT_SECRET` does not start. Scripts make
random values and keep them outside git (`deploy/compose/.run/`, `deploy/pki/out/`) or in Kubernetes
Secrets. The key in `src/test/resources` signs only the tokens of
the unit tests.

## Access-control matrix (role × endpoint)

Taken from the `SecurityConfig` of each service, with the role hierarchy applied. Any endpoint not
listed needs a valid token, except health, the metrics and the API documentation (`/v3/api-docs`, `/swagger-ui`).

### airports-routes

| Endpoint | ADMIN | FLIGHT_PLANNER | MAINTENANCE_ENGINEER | AUDITOR | ATCC | BACKOFFICE_OPERATOR | MAINTENANCE_TECHNICIAN | MAINTENANCE_SUPERVISOR | SERVICE |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| `/internal/replicas/**` |  |  |  |  |  |  |  |  | ✓ (own token) |
| `PUT /internal/flights/*` |  |  |  |  |  |  |  |  | ✓ (flight-ops only) |
| `/internal/**` |  |  |  |  |  |  |  |  | ✓ |
| `POST /api/airports` | ✓ |  |  |  |  | ✓ |  |  |  |
| `POST /api/airports/import` | ✓ |  |  |  |  | ✓ |  |  |  |
| `POST /api/airports/*/photos` | ✓ |  |  |  |  | ✓ |  |  |  |
| `POST /api/airports/*/certifications` | ✓ | ✓ |  |  | ✓ | ✓ |  |  |  |
| `GET /api/airports/search` | ✓ | ✓ |  | ✓ | ✓ | ✓ |  |  |  |
| `GET /api/airports/statistics/**` | ✓ |  |  | ✓ |  | ✓ |  |  |  |
| `GET /api/airports/grouped` | ✓ | ✓ |  | ✓ | ✓ | ✓ |  |  |  |
| `GET /api/airports/*/photos/*` | ✓ | ✓ |  | ✓ | ✓ | ✓ |  |  |  |
| `GET /api/airports/*/routes` | ✓ | ✓ |  | ✓ | ✓ |  |  |  |  |
| `GET /api/airports/*` | ✓ | ✓ |  | ✓ | ✓ | ✓ |  |  |  |
| `PATCH /api/airports/*/status` | ✓ |  |  |  |  | ✓ |  |  |  |
| `PATCH /api/airports/*/details` | ✓ |  |  |  |  | ✓ |  |  |  |
| `DELETE /api/airports/*` | ✓ |  |  |  |  | ✓ |  |  |  |
| `GET /api/routes/export` | ✓ |  |  | ✓ |  | ✓ |  |  |  |
| `POST /api/routes/import` | ✓ |  |  |  |  | ✓ |  |  |  |
| `GET /api/network/total-distance` | ✓ | ✓ |  | ✓ | ✓ |  |  |  |  |
| `GET /api/routes/alternatives` | ✓ | ✓ |  | ✓ | ✓ |  |  |  |  |
| `GET /api/routes/compatible` | ✓ | ✓ |  | ✓ | ✓ |  |  |  |  |
| `GET /api/routes/*/*/fuel-efficiency` | ✓ | ✓ |  | ✓ | ✓ |  |  |  |  |
| `POST /api/routes` | ✓ | ✓ |  |  | ✓ |  |  |  |  |
| `PUT /api/routes/*/*` | ✓ | ✓ |  |  | ✓ | ✓ |  |  |  |
| `PATCH /api/routes/*/*/deactivate` | ✓ | ✓ |  |  | ✓ | ✓ |  |  |  |
| `GET /api/routes/airport/*` | ✓ | ✓ |  | ✓ | ✓ |  |  |  |  |
| `GET /api/routes/search` | ✓ | ✓ |  | ✓ | ✓ |  |  |  |  |
| `GET /api/routes/*/*` | ✓ | ✓ |  | ✓ | ✓ |  |  |  |  |
| `GET /api/routes/*/*/history` | ✓ | ✓ |  | ✓ | ✓ |  |  |  |  |
| `GET /api/routes` | ✓ | ✓ |  | ✓ | ✓ |  |  |  |  |
| `DELETE /api/routes/*/*` | ✓ | ✓ |  |  | ✓ |  |  |  |  |

### aircraft-maintenance

| Endpoint | ADMIN | FLIGHT_PLANNER | MAINTENANCE_ENGINEER | AUDITOR | ATCC | BACKOFFICE_OPERATOR | MAINTENANCE_TECHNICIAN | MAINTENANCE_SUPERVISOR | SERVICE |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| `/internal/replicas/**` |  |  |  |  |  |  |  |  | ✓ (own token) |
| `PUT /internal/flights/*` |  |  |  |  |  |  |  |  | ✓ (flight-ops only) |
| `/internal/**` |  |  |  |  |  |  |  |  | ✓ |
| `GET /api/v3/aircraft/*/state` | ✓ | ✓ |  | ✓ | ✓ | ✓ |  |  |  |
| `GET /api/v3/aircraft/*/events` | ✓ |  |  | ✓ |  |  |  |  |  |
| `POST /api/v3/aircraft/projections/rebuild` | ✓ |  |  |  |  |  |  |  |  |
| `POST /api/aircrafts` | ✓ | ✓ |  |  | ✓ |  |  |  |  |
| `GET /api/aircrafts/search` | ✓ | ✓ |  | ✓ | ✓ |  |  |  |  |
| `PATCH /api/aircrafts/*` | ✓ |  |  |  |  | ✓ |  |  |  |
| `DELETE /api/aircrafts/*` | ✓ | ✓ |  |  | ✓ | ✓ |  |  |  |
| `GET /api/aircrafts/*/operational-hours` | ✓ | ✓ |  | ✓ | ✓ |  |  |  |  |
| `GET /api/aircrafts/*/utilization` | ✓ | ✓ |  | ✓ | ✓ |  |  |  |  |
| `GET /api/aircrafts/*` | ✓ | ✓ |  | ✓ | ✓ | ✓ |  |  |  |
| `POST /api/aircrafts/import` | ✓ |  |  |  |  | ✓ |  |  |  |
| `GET /api/aircrafts` | ✓ | ✓ |  | ✓ | ✓ | ✓ |  |  |  |
| `POST /api/aircraftModels` | ✓ |  |  |  |  | ✓ |  |  |  |
| `PATCH /api/aircraftModels/*` | ✓ |  |  |  |  | ✓ |  |  |  |
| `DELETE /api/aircraftModels/*` | ✓ |  |  |  |  | ✓ |  |  |  |
| `GET /api/aircraftModels/top-utilized` | ✓ |  |  | ✓ |  | ✓ |  |  |  |
| `POST /api/aircraftModels/import` | ✓ |  |  |  |  | ✓ |  |  |  |
| `GET /api/aircraftModels/*/image` | ✓ | ✓ |  | ✓ | ✓ | ✓ |  |  |  |
| `PATCH /api/aircraftModels/*/image` | ✓ |  |  |  |  | ✓ |  |  |  |
| `GET /api/aircraftModels/*` | ✓ | ✓ |  | ✓ | ✓ | ✓ |  |  |  |
| `GET /api/aircraftModels` | ✓ | ✓ |  | ✓ | ✓ | ✓ |  |  |  |
| `POST /api/maintenance/templates/import` | ✓ |  | ✓ |  |  |  | ✓ |  |  |
| `POST /api/maintenance/records/import` | ✓ |  | ✓ |  |  |  | ✓ |  |  |
| `POST /api/maintenance/parts/import` | ✓ |  | ✓ |  |  |  | ✓ | ✓ |  |
| `POST /api/maintenance/templates` | ✓ |  | ✓ |  |  |  | ✓ |  |  |
| `POST /api/maintenance/records` | ✓ |  | ✓ |  |  |  | ✓ |  |  |
| `POST /api/maintenance/parts` | ✓ |  | ✓ |  |  |  | ✓ | ✓ |  |
| `PATCH /api/maintenance/records/*` | ✓ |  | ✓ |  |  |  | ✓ |  |  |
| `PATCH /api/maintenance/templates/*` | ✓ |  | ✓ |  |  |  | ✓ |  |  |
| `PATCH /api/maintenance/parts/*` | ✓ |  | ✓ |  |  |  | ✓ | ✓ |  |
| `DELETE /api/maintenance/records/*` | ✓ |  | ✓ |  |  |  | ✓ |  |  |
| `DELETE /api/maintenance/templates/*` | ✓ |  | ✓ |  |  |  | ✓ |  |  |
| `DELETE /api/maintenance/parts/*` | ✓ |  | ✓ |  |  |  | ✓ | ✓ |  |
| `GET /api/maintenance/parts/search` | ✓ | ✓ | ✓ | ✓ | ✓ |  | ✓ | ✓ |  |
| `GET /api/maintenance/records/hours` | ✓ | ✓ |  | ✓ | ✓ |  |  |  |  |
| `GET /api/maintenance/records/due` | ✓ | ✓ | ✓ | ✓ | ✓ |  | ✓ | ✓ |  |
| `GET /api/maintenance/records/search` | ✓ | ✓ | ✓ | ✓ | ✓ |  | ✓ | ✓ |  |
| `GET /api/maintenance/records/ongoing` | ✓ | ✓ | ✓ | ✓ | ✓ |  | ✓ | ✓ |  |
| `GET /api/maintenance/records/aircraft/*` | ✓ | ✓ | ✓ | ✓ | ✓ |  | ✓ |  |  |
| `GET /api/maintenance/records/cost/aircraft/*` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |  | ✓ |  |
| `GET /api/maintenance/records/cost/model/*` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |  | ✓ |  |
| `GET /api/maintenance/records/turnaround/model/*` | ✓ | ✓ | ✓ | ✓ | ✓ |  | ✓ | ✓ |  |

### flight-ops

| Endpoint | ADMIN | FLIGHT_PLANNER | MAINTENANCE_ENGINEER | AUDITOR | ATCC | BACKOFFICE_OPERATOR | MAINTENANCE_TECHNICIAN | MAINTENANCE_SUPERVISOR | SERVICE |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| `/internal/replicas/**` |  |  |  |  |  |  |  |  | ✓ (own token) |
| `/internal/**` |  |  |  |  |  |  |  |  | ✓ |
| `POST /api/flights/import` | ✓ |  |  |  |  | ✓ |  |  |  |
| `POST /api/v2/flights/import` | ✓ |  |  |  |  | ✓ |  |  |  |
| `POST /api/flights` (v2, deprecated) | ✓ | ✓ |  |  | ✓ |  |  |  |  |
| `POST /api/v2/flights` (deprecated) | ✓ | ✓ |  |  | ✓ |  |  |  |  |
| `POST /api/v3/flights` | ✓ | ✓ |  |  | ✓ |  |  |  |  |
| `GET /api/flights` (v2, deprecated) | ✓ | ✓ |  | ✓ | ✓ |  |  |  |  |
| `GET /api/v2/flights` (deprecated) | ✓ | ✓ |  | ✓ | ✓ |  |  |  |  |
| `GET /api/v3/flights` | ✓ | ✓ |  | ✓ | ✓ |  |  |  |  |
| `GET /api/flights/reports/utilization` | ✓ |  |  | ✓ |  | ✓ |  |  |  |

In aircraft-maintenance, FLIGHT_PLANNER inherits ATCC (as in the other services) and
MAINTENANCE_ENGINEER inherits the maintenance technician and supervisor. AUDITOR reads every `GET`,
the aircraft's event history (`/api/v3/aircraft/*/events`) included.
