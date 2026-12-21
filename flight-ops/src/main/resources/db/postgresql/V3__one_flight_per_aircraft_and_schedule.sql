-- One row per aircraft registration and departure date/time.

delete from scheduled_flight f where exists (
    select 1 from scheduled_flight o
    where o.aircraft_registration = f.aircraft_registration
      and o.departure_date_time = f.departure_date_time
      and o.id < f.id);

alter table scheduled_flight add constraint uk_flight_aircraft_departure
    unique (aircraft_registration, departure_date_time);
