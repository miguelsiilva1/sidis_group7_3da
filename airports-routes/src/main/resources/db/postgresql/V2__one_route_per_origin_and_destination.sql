-- One row per origin and destination.

delete from route_history where route_id in (
    select r.id from route r where exists (
        select 1 from route o
        where o.origin_iata_code = r.origin_iata_code
          and o.destination_iata_code = r.destination_iata_code
          and o.id < r.id));

delete from route r where exists (
    select 1 from route o
    where o.origin_iata_code = r.origin_iata_code
      and o.destination_iata_code = r.destination_iata_code
      and o.id < r.id);

alter table route add constraint uk_route_origin_destination
    unique (origin_iata_code, destination_iata_code);
