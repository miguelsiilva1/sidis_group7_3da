-- aircraft_event_lock: one row, locked by every append (SELECT ... FOR UPDATE), so that appends
-- run one at a time across the replicas and global_position is committed in order. A projection
-- reading "after position p" then never misses an event that was numbered before p but committed
-- after it.
CREATE TABLE aircraft_event_lock (
    id integer primary key
);
INSERT INTO aircraft_event_lock (id) VALUES (1);

-- Projections shared by the replicas: how far each has gone (global_position). The replica that
-- publishes a batch locks the row, so one event is published by one replica.
CREATE TABLE aircraft_projection_checkpoint (
    name     varchar(64) primary key,
    position bigint not null
);
-- The aircraft.* events of Assignment 2 (RabbitMQ), which feed the read models
INSERT INTO aircraft_projection_checkpoint (name, position) VALUES ('a2-events', 0);
