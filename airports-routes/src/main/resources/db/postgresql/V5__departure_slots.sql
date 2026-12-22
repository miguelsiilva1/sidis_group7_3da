-- Departure slots (Assignment 3, step T2 of the "Schedule Flight Operation" Saga), shared by
-- all replicas of airports-routes in PostgreSQL.

create table airport_slot_capacity (
    airport_code varchar(3) not null,
    slots_per_hour integer not null,
    primary key (airport_code),
    constraint ck_slots_per_hour_positive check (slots_per_hour > 0)
);

create table departure_slot (
    flight_operation_id varchar(64) not null,
    airport_code varchar(3) not null,
    slot_hour timestamp(6) with time zone not null,
    slot_number integer not null,
    primary key (flight_operation_id),
    constraint uk_departure_slot unique (airport_code, slot_hour, slot_number)
);

insert into airport_slot_capacity (airport_code, slots_per_hour) values ('LIS', 4), ('OPO', 3);
