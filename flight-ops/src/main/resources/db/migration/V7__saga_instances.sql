-- Persistent state of every "Schedule Flight Operation" (SFO) Saga instance, so a replica
-- that restarts in the middle of a Saga can resume or compensate it. Standard SQL (works on
-- both H2 and PostgreSQL once the group moves the shared Saga store there).

create table saga_instance (
    saga_id varchar(64) not null,
    flight_id varchar(64),
    aircraft_registration varchar(32) not null,
    aircraft_model varchar(100),
    origin_iata_code varchar(3) not null,
    destination_iata_code varchar(3) not null,
    departure_date_time timestamp(6) with time zone not null,
    arrival_date_time timestamp(6) with time zone not null,
    status varchar(32) not null,
    current_step varchar(32) not null,
    t2_slot_reserved boolean not null default false,
    t3_aircraft_reserved boolean not null default false,
    t2_slot_airport varchar(3),
    t2_slot_hour timestamp(6) with time zone,
    t2_slot_number integer,
    recovery_attempts integer not null default 0,
    last_error varchar(500),
    version bigint not null default 0,
    created_at timestamp(6) with time zone not null,
    updated_at timestamp(6) with time zone not null,
    primary key (saga_id)
);

create index idx_saga_instance_status_updated on saga_instance (status, updated_at);
create index idx_saga_instance_aircraft_status on saga_instance (aircraft_registration, status);
