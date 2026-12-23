package aisafe.flights.application.dtos;

import aisafe.flights.domain.ScheduledFlight;

import java.time.OffsetDateTime;

/**
 * Representation of a flight operation in API v3 (variant A3), where {@code status} is an object
 * {@code { code, reason, changedAt }} instead of a plain string.
 */
public record FlightV3Response(
        Long id,
        String aircraftId,
        String originIataCode,
        String destinationIataCode,
        OffsetDateTime departureDateTime,
        OffsetDateTime arrivalDateTime,
        FlightStatusV3 status
) {
    public static FlightV3Response from(ScheduledFlight flight, String sagaReason) {
        OffsetDateTime changedAt = flight.getStatusChangedAt() != null
                ? flight.getStatusChangedAt()
                : flight.getDepartureDateTime();
        return new FlightV3Response(
                flight.getId(),
                flight.getAircraftRegistrationNumber().getNumber(),
                flight.getOriginCode().getCode(),
                flight.getDestinationCode().getCode(),
                flight.getDepartureDateTime(),
                flight.getArrivalDateTime(),
                FlightStatusV3.from(flight.getStatus(), changedAt, sagaReason)
        );
    }

    public static FlightV3Response from(FlightResponse v2) {
        return new FlightV3Response(
                v2.id(),
                v2.aircraftId(),
                v2.originIataCode(),
                v2.destinationIataCode(),
                v2.departureDateTime(),
                v2.arrivalDateTime(),
                FlightStatusV3.from(v2.status(), v2.departureDateTime(), null)
        );
    }
}
