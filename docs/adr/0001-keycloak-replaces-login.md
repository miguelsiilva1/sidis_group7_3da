# 0001 - Keycloak issues the tokens; the services keep validating them locally

**Status:** Accepted (WP4)

## Context
Assignment 3 asks for an OAuth2 authorisation server that issues JWT access tokens, with the roles
ADMIN, FLIGHT_PLANNER, MAINTENANCE_ENGINEER and AUDITOR, and for every service to validate tokens
locally (signature, issuer, audience, expiration). Until now the login service signed HMAC tokens
with a secret shared by every service, and the replicas minted their own HMAC service tokens
(`ServiceTokens`).

## Decision
- Keycloak (one instance, realm `aisafe`, `deploy/keycloak/`) issues RS256 tokens. Clients:
  `aisafe-cli` (public, password grant, for Postman/Newman) and one confidential client per service
  (Client Credentials, service account with role `SERVICE`). An audience mapper puts `aisafe` in `aud`.
- `JwtTokenValidator` (common) checks Keycloak tokens against the realm's JWK set, plus issuer,
  audience and expiration. User = `preferred_username` (service accounts become `service:<client>`),
  roles = realm roles. The four `SecurityConfig`s did not change.
- The A1 roles stay; the new ones are added. Where a new role means the same as an old one, the role
  hierarchy maps it (in airports-routes: FLIGHT_PLANNER inherits ATCC; AUDITOR is added to every GET).
- The services use Client Credentials for their own calls (ADR 0005). The HMAC tokens of the login
  service are accepted only by a service that is given `JWT_SECRET`, which has no default; with
  Keycloak it is not given. The login service is no longer deployed.
- Passwords and client secrets are `${...}` placeholders in the realm file, filled from the Secret
  `keycloak-realm`; `deploy/setup.sh` generates them, and they are only in the cluster.

## Alternatives
- Keep the login service and only add roles: does not meet "OAuth2 authorisation server".
- Spring Authorization Server inside login: more code to maintain, same result.
- Ask Keycloak about every token (introspection): one network call per request, and Keycloak
  becomes a single point of failure for every read.

## Consequences
- Keycloak is the heaviest pod (512 to 768 Mi) and starts slowly; it runs as one instance.
- `start-dev` (embedded database) is used: one file on its disk. A limitation to
  write in the report; a production Keycloak would use PostgreSQL and `start`.
- Issuer and JWK URL are configured apart (`security.oauth2.issuer-uri`, `security.oauth2.jwk-set-uri`):
  the issuer is the public address, the keys are fetched inside the cluster.
- The Postman collections log in at Keycloak (`auth` in the environment).
- Keycloak keeps its database, and so its keys, on a disk: with new keys, the tokens already issued would be
  refused, and the services could not call each other until theirs ended. The import only happens on an empty disk.
- Still to do: remove the module `login` and the sample passwords in its `Bootstrap`.
