# Report sections: security (WP4), deployment and governance (WP5)

**Author of these sections:** Miguel Silva. Draft, to be joined with the sections of the other two members.

## Security

### Authentication and authorisation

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
assignments. AUDITOR only reads. The complete role × endpoint matrix is in `docs/security.md`.

FLIGHT_PLANNER inherits what ATCC can do, in every service. MAINTENANCE_ENGINEER inherits the maintenance technician and
supervisor in aircraft-maintenance and has nothing to do in the other services. AUDITOR reads every `GET`, the event
history of an aircraft (`GET /api/v3/aircraft/{id}/events`) included, and changes nothing.

### User token or service token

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

### Commands over RabbitMQ

Messages carry no token. The broker authenticates each service by its certificate and user, and permissions limit what
it can write to. All services may write to the commands exchange, so permissions alone did not stop one of them from
releasing the slots of another one's Saga. The commands of step T2 are therefore accepted only from flight-ops, and the
sender is read from the `user_id` of the message, which RabbitMQ compares with the connection it came from.

Tested on Kubernetes with the administrator of the broker, who can publish to any exchange:

| Attempt | Result |
|---|---|
| `slot.release` with a header that says flight-ops | refused with 403, written to the audit log, slot kept |
| `slot.release` with `user_id` flight-ops | refused by RabbitMQ (`PRECONDITION_FAILED`) |

### Encryption in transit and certificates

A private certificate authority of the group (RSA 4096, SHA-256) issues one certificate per component. Services accept
only connections with a certificate of that authority, and check the one of the server they call. RabbitMQ listens only
on its TLS port. Clients from outside need no certificate: they reach the entry, which answers 404 to `/internal/**`.

The private key of the authority stays on the computer that deploys. Renewing means running `deploy/pki/make-certs.sh`
and deploying again (ADR 0006).

The statement asks for MD5withRSA, for old equipment. It was not followed: collisions in MD5 let an attacker forge
certificates, and current Java refuses certificates signed with it.

### Secrets

No password, key or certificate is in the repository. Scripts create random values, kept in Kubernetes Secrets (or in a
folder ignored by git, with Docker Compose). A service without its credentials does not start: there are no defaults.

### Accountability (variant Q3)

Every HTTP request and every command is written to an audit log with the time, the user or service, the roles, the
operation, the result, the replica and the correlation identifier. For aircraft, the event store is also the audit
trail: each event keeps the user of the token (or the service, for `service:<name>` tokens) and the correlation
identifier, and AUDITOR reads it at `GET /api/v3/aircraft/{id}/events` (ADR 0009).

## Deployment and governance

### Kubernetes

The whole system is installed from scratch with `deploy/setup.sh`, on one node (k3s in Docker) or on three virtual
machines. Each service has three replicas, a ConfigMap, Secrets, liveness and readiness probes, and requests and limits.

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
| Postman collections | 415 of 415 assertions |
| Requests while replicas are stopped | 0 failed of 8163 |

The installation on three machines has not been repeated since Keycloak and mutual TLS were added.

### CI/CD pipeline

| Stage | State |
|---|---|
| Build and unit tests (1412) | done |
| Whole system in Docker Compose, TLS checks and Postman collections with Newman | done |
| Images built and published in the GitHub registry, tagged with the commit | done |
| Contract tests, and the tests of the alerts | done |
| Deployment to a k3s cluster created on the runner, with the checks and a Blue-Green rollback | done |

GitHub cannot reach a cluster at home, so the pipeline creates one on the runner with the same script that deploys
anywhere else (ADR 0004). In the run of 22/12/2026 every stage passed in under 10 minutes; the Blue-Green deployment had
4879 requests and 0 failed.

### Contracts

Two contracts with Pact, both with flight-ops as consumer and airports-routes as provider: the HTTP calls, and the replies
to step T2 (variant D1). The tests of flight-ops write what it expects in `pacts/`; airports-routes proves it with its
real code. There are 10 interactions in all.

To check that they detect a break, two fields were renamed in a copy of airports-routes (`slotNumber` and
`distanceKm`): exactly the two tests that use them failed.

### Blue-Green deployment of flight-ops (variant D1)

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

### Deprecation plan of version 2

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

Limit: the headers are in the successful answers to scheduling and listing flights, not yet in errors or in the import.

## Known limitations of these parts

- One instance of Keycloak, of RabbitMQ and of each PostgreSQL. The statement allows it, but each is a single point of
  failure: without PostgreSQL there are no new reservations.
- Certificates are renewed by hand.
- During a Blue-Green deployment, a flight written in the last 3 s before a switch may not be found by its id for a moment.
- One computer with 8 GB for Docker cannot run the observability tools and a Blue-Green deployment together: when tried,
  the node ran out of memory and 240 of 2141 requests failed.
- A token cannot be revoked before its 15 minutes end.
