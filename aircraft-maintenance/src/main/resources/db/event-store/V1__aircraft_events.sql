-- The aircraft event store (Assignment 3, WP1 c): one PostgreSQL shared by every replica of
-- aircraft-maintenance, apart from each replica's own H2 (db/migration). Written to run on
-- PostgreSQL and on H2 in PostgreSQL mode (the local default and the tests).
--
-- aircraft_event: append-only, never updated or deleted. One stream per aircraft (its
-- registration), numbered 1, 2, 3... The unique (stream_id, version) is the optimistic concurrency:
-- two writers that read the same version cannot both append the next one.
-- global_position orders all events of all streams, for the projections.
CREATE TABLE aircraft_event (
    global_position bigint generated always as identity primary key,
    event_id        uuid not null,
    stream_id       varchar(255) not null,
    version         bigint not null,
    type            varchar(64) not null,
    schema_version  integer not null,
    payload         text not null,
    -- who caused the event (the user of the JWT, or the one a Saga command names) and the service
    -- that brought it, when it came from another service: the event store is the audit trail
    principal       varchar(255) not null,
    via             varchar(255),
    correlation_id  varchar(64),
    occurred_at     timestamp(6) with time zone not null,
    constraint uk_aircraft_event_id unique (event_id),
    constraint uk_aircraft_event_stream_version unique (stream_id, version),
    constraint ck_aircraft_event_version check (version > 0)
);

-- aircraft_snapshot: the state of an aircraft after event number "version" of its stream, so that
-- loading it replays only the events after the latest snapshot.
CREATE TABLE aircraft_snapshot (
    stream_id      varchar(255) not null,
    version        bigint not null,
    schema_version integer not null,
    state          text not null,
    occurred_at    timestamp(6) with time zone not null,
    primary key (stream_id, version)
);
