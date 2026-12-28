# 0012 - Horizontal autoscaling of the read side of airports-routes

**Status:** Accepted

## Context
A group of 4 students has to autoscale at least one service (Kubernetes HPA), with evidence from a load test. The replicas
of our services are not alike: they form a ring of three, and a record is held by two of them (Assignment 1). With an
autoscaler on that StatefulSet, a new replica would not be in the ring (a record written to it would be on it alone), and
removing one would take away one of the two copies.

## Decision
- The ring stays with three members. What is scaled is a second set, `airports-routes-read`, of **query replicas**
  (`REPLICA_ROLE=query`): the read side of the CQRS of Assignment 2, without the write side.
- A query replica has its own read model, kept by the events and filled when it starts, and a copy of the catalogs. It is
  not in the ring, takes no commands and refuses writes (405). Its database is in memory: nothing is lost with it.
- It is ready only once it has copied the catalogs from a member. Before that it would answer empty listings.
- The entry sends it only listings and reports, which already came from the read model of any replica. What is read by its
  key stays with the members, so that it can be read right after being written.
- `HorizontalPodAutoscaler`: 1 to 4 replicas, for 60% of the CPU they request (250m). Up to 2 more every 15 s; down one at a
  time, after a quiet minute.
- `deploy/setup.sh autoscaling` installs it, apart from the rest because of its memory. `deploy/autoscaling-test.py`
  makes the load and writes the evidence.

## Alternatives
- **The autoscaler on the ring**, with the ring changing size: every record would have to move when it changes.
- **airports-routes without state**, all in PostgreSQL: it takes out the replication of Assignment 1 (ADR 0007).
- **Requests per second in place of CPU**: closer to what clients feel, but it needs one more component (an adapter from
  Prometheus). The work of these queries is CPU, so it follows the load.

## Consequences
- airports-routes has 4 to 7 replicas, and 1 to 4 more read models that receive every event.
- A new replica takes the time of a JVM to start. The members answer meanwhile, and the entry sends nothing to a
  replica that is not ready.
- The liveness of a query replica includes its database, unlike that of the members: the database is in memory and only its
  own, so starting it again loses nothing and cures one that stopped answering.
- The queue of a query replica is deleted by RabbitMQ 10 minutes after it goes (`x-expires`), or it would keep every event.
- Writes do not scale with this. They are limited by the ring and by the shared PostgreSQL (ADR 0007).
- On one computer the replicas share the same processors: the test shows that they come, answer and go, not that the
  system gets faster. For that, the nodes need free CPU.
- The cluster in a container was made without the metrics-server; one made before this has to be made again.
