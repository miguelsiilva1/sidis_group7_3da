-- The flight operations whose slot was released (the compensation of step T2). They are kept: the
-- broker delivers at least once, so a copy of a reservation request can arrive after the release,
-- and it must be refused instead of taking a slot for a flight that no longer exists.
CREATE TABLE released_flight_operation (
    flight_operation_id varchar(64) not null,
    released_at timestamp(6) with time zone not null,
    primary key (flight_operation_id)
);
