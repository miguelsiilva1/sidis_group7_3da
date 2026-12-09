-- Departure slots (Assignment 3, step T2 of the "Schedule Flight Operation" Saga).
--
-- airport_slot_capacity: slots per hour of an airport; an airport without a row uses
-- aisafe.slots.default-per-hour.
-- departure_slot: one row per slot held. The flight operation is the key (a repeated request finds
-- its slot), and the unique (airport, hour, number) is what keeps an hour within its capacity even
-- when two requests arrive at the same time: the second insert of a number fails and takes the next.
CREATE TABLE airport_slot_capacity (
    airport_code varchar(3) not null,
    slots_per_hour integer not null,
    primary key (airport_code),
    constraint ck_slots_per_hour_positive check (slots_per_hour > 0)
);

CREATE TABLE departure_slot (
    flight_operation_id varchar(64) not null,
    airport_code varchar(3) not null,
    slot_hour timestamp(6) with time zone not null,
    slot_number integer not null,
    primary key (flight_operation_id),
    constraint uk_departure_slot unique (airport_code, slot_hour, slot_number)
);

-- Seed: the busiest airports of the sample data get more slots; the rest use the default.
INSERT INTO airport_slot_capacity (airport_code, slots_per_hour) VALUES ('LIS', 4), ('OPO', 3);
