-- How far this replica's projection of the aircraft event store has gone (global_position of the
-- last event applied to the aircrafts table). 0: not started, the table is rebuilt from scratch.
create table event_projection (
    name     varchar(64) primary key,
    position bigint not null
);
insert into event_projection (name, position) values ('aircrafts', 0);
