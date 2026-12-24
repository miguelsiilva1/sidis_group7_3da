# 8. Security (WP4)

**Author:** Miguel Silva.

## 8.1 Authentication and authorisation

Keycloak is the OAuth2 authorisation server (realm `aisafe`). It replaced the login service of Assignments 1 and 2
(ADR 0001). Each service is a resource server and validates the tokens by itself: RS256 signature, with the public keys
of Keycloak kept in memory, issuer, audience and expiration (15 minutes). A request without a valid token gets 403.

Validating locally means that a stop of Keycloak does not stop the services: the tokens already issued stay valid until
they end. The cost is that a token cannot be revoked before that, which is why it lives only 15 minutes.

| Flow | Grant | Used by |
|---|---|---|
| User to service | password | Postman and Newman, which have no browser |
| Service to service | client credentials | each service, with its own client and secret |

A web or mobile client would use Authorization Code with PKCE. The password grant was accepted only for the test tools.

The roles of the statement (ADMIN, FLIGHT_PLANNER, MAINTENANCE_ENGINEER, AUDITOR) were added to those of the previous
assignments. AUDITOR only reads. The matrix is in 8.2.

FLIGHT_PLANNER inherits what ATCC can do, in every service. MAINTENANCE_ENGINEER inherits the maintenance technician and
supervisor in aircraft-maintenance and has nothing to do in the other services. AUDITOR reads every `GET`, the event
history of an aircraft (`GET /api/v3/aircraft/{id}/events`) included, and changes nothing.

## 8.2 Access-control matrix (role × endpoint)

Taken from the `SecurityConfig` of each service, with the inheritance applied; endpoints with the same access share a
row. The four roles of the statement are ADM (ADMIN), FP (FLIGHT_PLANNER), ME (MAINTENANCE_ENGINEER) and AUD (AUDITOR).
From the previous assignments: ATCC, BO (BACKOFFICE_OPERATOR), MT (MAINTENANCE_TECHNICIAN) and MS
(MAINTENANCE_SUPERVISOR). SVC is the token of a service (SERVICE); "own" means only of that same service, and a name
only of that one. Any other endpoint needs a valid token, except health, the metrics and the API documentation. One line per endpoint: [security.md](../security.md).

| **airports-routes** | ADM | FP | ME | AUD | ATCC | BO | MT | MS | SVC |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| `/internal/replicas/**` |  |  |  |  |  |  |  |  | own |
| PUT `/internal/flights/*` |  |  |  |  |  |  |  |  | flight-ops |
| `/internal/**` |  |  |  |  |  |  |  |  | ✓ |
| POST `/api/airports`, `/api/airports/import`, `/api/airports/*/photos`, `/api/routes/import`<br>PATCH `/api/airports/*/status`, `/api/airports/*/details`<br>DELETE `/api/airports/*` | ✓ |  |  |  |  | ✓ |  |  |  |
| POST `/api/airports/*/certifications`<br>PUT `/api/routes/*/*`<br>PATCH `/api/routes/*/*/deactivate` | ✓ | ✓ |  |  | ✓ | ✓ |  |  |  |
| GET `/api/airports/search`, `/api/airports/grouped`, `/api/airports/*/photos/*`, `/api/airports/*` | ✓ | ✓ |  | ✓ | ✓ | ✓ |  |  |  |
| GET `/api/airports/statistics/**`, `/api/routes/export` | ✓ |  |  | ✓ |  | ✓ |  |  |  |
| GET `/api/airports/*/routes`, `/api/network/total-distance`, `/api/routes/alternatives`, `/api/routes/compatible`, `/api/routes/*/*/fuel-efficiency`, `/api/routes/airport/*`, `/api/routes/search`, `/api/routes/*/*`, `/api/routes/*/*/history`, `/api/routes` | ✓ | ✓ |  | ✓ | ✓ |  |  |  |  |
| POST `/api/routes`<br>DELETE `/api/routes/*/*` | ✓ | ✓ |  |  | ✓ |  |  |  |  |

| **aircraft-maintenance** | ADM | FP | ME | AUD | ATCC | BO | MT | MS | SVC |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| `/internal/replicas/**` |  |  |  |  |  |  |  |  | own |
| PUT `/internal/flights/*` |  |  |  |  |  |  |  |  | flight-ops |
| `/internal/**` |  |  |  |  |  |  |  |  | ✓ |
| GET `/api/v3/aircraft/*/state`, `/api/aircrafts/*`, `/api/aircrafts`, `/api/aircraftModels/*/image`, `/api/aircraftModels/*`, `/api/aircraftModels` | ✓ | ✓ |  | ✓ | ✓ | ✓ |  |  |  |
| GET `/api/v3/aircraft/*/events` | ✓ |  |  | ✓ |  |  |  |  |  |
| POST `/api/v3/aircraft/projections/rebuild` | ✓ |  |  |  |  |  |  |  |  |
| POST `/api/aircrafts` | ✓ | ✓ |  |  | ✓ |  |  |  |  |
| GET `/api/aircrafts/search`, `/api/aircrafts/*/operational-hours`, `/api/aircrafts/*/utilization`, `/api/maintenance/records/hours` | ✓ | ✓ |  | ✓ | ✓ |  |  |  |  |
| PATCH `/api/aircrafts/*`, `/api/aircraftModels/*`, `/api/aircraftModels/*/image`<br>POST `/api/aircrafts/import`, `/api/aircraftModels`, `/api/aircraftModels/import`<br>DELETE `/api/aircraftModels/*` | ✓ |  |  |  |  | ✓ |  |  |  |
| DELETE `/api/aircrafts/*` | ✓ | ✓ |  |  | ✓ | ✓ |  |  |  |
| GET `/api/aircraftModels/top-utilized` | ✓ |  |  | ✓ |  | ✓ |  |  |  |
| POST `/api/maintenance/templates/import`, `/api/maintenance/records/import`, `/api/maintenance/templates`, `/api/maintenance/records`<br>PATCH `/api/maintenance/records/*`, `/api/maintenance/templates/*`<br>DELETE `/api/maintenance/records/*`, `/api/maintenance/templates/*` | ✓ |  | ✓ |  |  |  | ✓ |  |  |
| POST `/api/maintenance/parts/import`, `/api/maintenance/parts`<br>PATCH `/api/maintenance/parts/*`<br>DELETE `/api/maintenance/parts/*` | ✓ |  | ✓ |  |  |  | ✓ | ✓ |  |
| GET `/api/maintenance/parts/search`, `/api/maintenance/records/due`, `/api/maintenance/records/search`, `/api/maintenance/records/ongoing`, `/api/maintenance/records/turnaround/model/*` | ✓ | ✓ | ✓ | ✓ | ✓ |  | ✓ | ✓ |  |
| GET `/api/maintenance/records/aircraft/*` | ✓ | ✓ | ✓ | ✓ | ✓ |  | ✓ |  |  |
| GET `/api/maintenance/records/cost/aircraft/*`, `/api/maintenance/records/cost/model/*` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |  | ✓ |  |

| **flight-ops** | ADM | FP | ME | AUD | ATCC | BO | MT | MS | SVC |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| `/internal/replicas/**` |  |  |  |  |  |  |  |  | own |
| `/internal/**` |  |  |  |  |  |  |  |  | ✓ |
| POST `/api/flights/import`, `/api/v2/flights/import` | ✓ |  |  |  |  | ✓ |  |  |  |
| POST `/api/flights` (deprecated), `/api/v2/flights` (deprecated), `/api/v3/flights` | ✓ | ✓ |  |  | ✓ |  |  |  |  |
| GET `/api/flights` (deprecated), `/api/v2/flights` (deprecated), `/api/v3/flights` | ✓ | ✓ |  | ✓ | ✓ |  |  |  |  |
| GET `/api/flights/reports/utilization` | ✓ |  |  | ✓ |  | ✓ |  |  |  |

## 8.3 User token or service token

| | Passing the user's token on | A token of the service |
|---|---|---|
| Who the other side sees | the user | the service |
| Works without a user (start-up, scheduled tasks) | no | yes |
| If a service is compromised | it can act as every user that calls it | it can act only as itself |
| Audit | the user is known everywhere | the user is known only where they called |

Both are used (ADR 0005). Between replicas of the same service, a client's request is forwarded with the user's token:
it is the same request, and the same role rules apply. Every internal route (`/internal/**`) takes only a service token,
so the token of a user gets 403 there, even that of an administrator. The replication routes (`/internal/replicas/**`)
take only the token of the service itself: another service gets 403.

## 8.4 Commands over RabbitMQ

Messages carry no token. The broker authenticates each service by its certificate and user, and permissions limit what
it can write to. All services may write to the commands exchange, so permissions alone did not stop one of them from
releasing the slots of another one's Saga. The commands of step T2 are therefore accepted only from flight-ops, and the
sender is read from the `user_id` of the message, which RabbitMQ compares with the connection it came from.

Tested on Kubernetes with the administrator of the broker, who can publish to any exchange:

| Attempt | Result |
|---|---|
| `slot.release` with a header that says flight-ops | refused with 403, written to the audit log, slot kept |
| `slot.release` with `user_id` flight-ops | refused by RabbitMQ (`PRECONDITION_FAILED`) |

## 8.5 Encryption in transit and certificates

A private certificate authority of the group (RSA 4096, SHA-256) issues one certificate per component. Services accept
only connections with a certificate of that authority, and check the one of the server they call. RabbitMQ listens only
on its TLS port. Clients from outside need no certificate: they reach the entry, which answers 404 to `/internal/**`.

The private key of the authority stays on the computer that deploys. Renewing means running `deploy/pki/make-certs.sh`
and deploying again (ADR 0006).

The statement asks for MD5withRSA, for old equipment. It was not followed: collisions in MD5 let an attacker forge
certificates, and current Java refuses certificates signed with it.

## 8.6 Secrets

No password, key or certificate is in the repository. Scripts create random values, kept in Kubernetes Secrets (or in a
folder ignored by git, with Docker Compose). A service without its credentials does not start: there are no defaults.

## 8.7 Accountability (variant Q3)

Every HTTP request and every command is written to an audit log with the time, the user or service, the roles, the
operation, the result, the replica and the correlation identifier. For aircraft, the event store is also the audit
trail: each event keeps the user of the token (or the service, for `service:<name>` tokens) and the correlation
identifier, and AUDITOR reads it at `GET /api/v3/aircraft/{id}/events` (ADR 0009).
