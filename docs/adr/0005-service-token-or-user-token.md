# 0005 - Services call each other with their own token; only the same request keeps the user's

**Status:** Accepted (WP4)

## Context
Assignment 3 asks for the Client Credentials grant in internal calls. Until now a service passed on the
user's token, and the `/internal` routes accepted any valid token, so any user who reached them could
read or write there.

## Decision
- A call to `/internal/**` always carries the token of the calling service (`ServiceTokens`), also
  when it starts in a user's request. `/internal/**` requires the role `SERVICE` in the three services.
- When a replica forwards a client's `/api` request to the replica that holds the data, the user's token
  goes with it: same service, same request, same rules.
- The token is cached and renewed at four fifths of its life; if Keycloak fails, it is used until 5 s
  before its end, then calls that need it answer 503.

## Alternatives
- Pass the user's token everywhere: the called service knows the user, but there is none in scheduled
  work and in Saga steps retried later, the token may expire in the middle, and `/internal` stays open
  to users.
- Token exchange (RFC 8693), a token for the service "on behalf of" the user: keeps both identities, at
  the cost of a request to Keycloak per user and call.

## Consequences
- The called service does not know the user. Where it matters (the principal in the events of the
  aircraft), the command has to carry it as data, stated by a service that is authenticated.
- Every service has one secret more. Leaking it gives only the role `SERVICE`, and with mutual TLS the
  thief also needs a certificate.
- Keycloak stopping for less than 3 minutes is not noticed by the calls between services.
