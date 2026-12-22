-- Unique external flight id across replicas.

alter table scheduled_flight add column flight_id bigint;
update scheduled_flight set flight_id = id;
alter table scheduled_flight alter column flight_id set not null;
alter table scheduled_flight add constraint uk_flight_id unique (flight_id);
