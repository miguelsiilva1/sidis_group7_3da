# 0011 - The route queries of flight-ops (C2) over gRPC

**Status:** Implemented (accepted when the group merges the branch)

## Context
A group of 4 students has to implement one internal synchronous interaction again with gRPC, with its Protocol Buffers
contract in the contract tests. Between services almost everything is already asynchronous: the steps of the Sagas are
commands over RabbitMQ (required by WP1), and most queries are answered by a local copy. What is left as a question that
waits for its answer is contract C2: flight-ops asks airports-routes for a route that its copy does not have, before T1.

## Decision
- The contract is `grpc-contracts/src/main/proto/aisafe/routes/v1/route_queries.proto`. The Java is generated from it in a
  module of its own, used by the two services.
- airports-routes answers on port 9082 (`GrpcServer`), with the same code as the query over RabbitMQ (`RouteLookup`): its
  own data, or a peer's.
- flight-ops connects to each ready replica (the headless Service `airports-routes-grpc`) and uses them in turns. The
  mandatory values of the calls to airports-routes stay as they were, in `AirportsRoutesResilience`: 3 attempts, a
  circuit breaker of 50% over 17 calls, and 950 ms, which is also the deadline of the gRPC call. The retries of gRPC are off.
- Security is the same as over HTTP: mutual TLS with the group's CA, the token of the service, only flight-ops may call,
  and every call is in the audit trail.
- `GRPC_ENABLED` turns it on, in the two services: on in k3s and in compose. Without it C2 goes as before.
- The contract test follows the idea of Pact: `RouteQueriesGrpcContractTest` of flight-ops writes what it expects to
  `pacts/grpc/`, and `FlightOpsGrpcContractTest` of airports-routes proves it with its real code. The messages are kept
  also in their bytes, so a field that changes number is caught.

## Alternatives
- **Step T2 or T3 over gRPC**: the statement asks for the commands and replies of the Saga through the broker.
- **The peer queries between replicas over gRPC**: they are generic (any path of any controller); a typed contract would
  mean one method for each route of the API.
- **Pact with its plugin for Protocol Buffers**: it downloads a program from GitHub when the tests run, on every computer
  and in the pipeline.
- **Through the entry (Envoy)**: one more hop, for something the client does by itself (one connection to each replica).

## Consequences
- It is called seldom: only when the copy of the routes does not have the route (one that does not exist, or was created
  a moment ago). The gain in speed is not the reason.
- The first call paid for the DNS lookup and the TLS handshake inside its 950 ms, and was repeated. The connections are
  now opened when flight-ops starts.
- A client only looks for new replicas when it loses a connection, so the server closes each one after a minute.
- While an update goes on, a replica that still runs the version without gRPC does not answer on 9082: the call goes to
  another one.
