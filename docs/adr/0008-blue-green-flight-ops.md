# 0008 - Blue-Green deployment of flight-ops, with the data copied between the two colours

**Status:** Accepted

## Context
Variant D1 asks for a Blue-Green deployment of flight-ops, with a rollback. Each replica of flight-ops keeps its
flights in its own H2 and copies them to the next replica. A second set of replicas would start empty, and what clients
wrote to it would be lost in a rollback.

## Decision
- Blue is the set of `deploy/setup.sh` (`flight-ops-0..2`). Green (`flight-ops-green-3..5`) exists only during a
  deployment, made by `deploy/blue-green.sh` from Blue's own definition.
- The entry sends clients to the service `flight-ops-live`, which selects a colour. Changing it is the switch, and
  changing it back is the rollback.
- `MirrorSync` keeps the data equal: every 3 s, and before accepting traffic, each replica asks the other colour for what
  it holds and applies what is newer. It uses the export and the stamps that replication already had.
- To finish, Blue gets the new version while it has no clients, takes them back, and Green is removed.

## Alternatives
- The two colours in one ring of six replicas: with replication factor 2, removing a colour loses the records that only
  it held.
- Everything of flight-ops in PostgreSQL: no copy needed, but a stop of that database would stop the reads too (ADR 0007).
- Changing colours for good, without going back to Blue: one switch less, but the names of the replicas, their ports and
  their peers would change at each deployment.

## Consequences
- Measured on one node, with a switch, a rollback, a second switch and the end, under continuous traffic: 8395 requests,
  0 failed. Afterwards the 1326 completed Sagas all had their flight in Blue, with two copies each.
- The three replicas of Green start at once, so the first one fills its lists before the others have their part of the
  flights (seen: 148 of 229). `start` therefore waits for one more round of the reconciliation, every 10 s in Green.
- The queues of Green are deleted with it: they are durable, and would keep every event from then on.
- What is written in the last 3 s before a switch may be missing for a moment when a flight is read by its id. Lists are
  not affected: they come from the read model, which RabbitMQ feeds in both colours.
- During a deployment there are three more replicas (about 1.2 GB), and both versions run at once: a change to the
  database, the events or the commands has to work with the version before.
