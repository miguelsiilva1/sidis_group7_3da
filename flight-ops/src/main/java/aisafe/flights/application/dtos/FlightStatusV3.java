package aisafe.flights.application.dtos;

import aisafe.flights.domain.FlightStatus;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/**
 * Breaking change of API v3 (Group 7, variant A3): replaces the plain {@code status} string with
 * an object carrying a renamed code, a human-readable reason and the change timestamp.
 */
public record FlightStatusV3(String code, String reason, OffsetDateTime changedAt) {

    public static FlightStatusV3 from(FlightStatus status, OffsetDateTime changedAt) {
        OffsetDateTime timestamp = changedAt != null ? changedAt : OffsetDateTime.now(ZoneOffset.UTC);
        return switch (status) {
            case PENDING -> new FlightStatusV3("AWAITING_CONFIRMATION", "Saga in progress awaiting route and aircraft reservations", timestamp);
            case SCHEDULED -> new FlightStatusV3("CONFIRMED", "All Saga reservations confirmed", timestamp);
            case DELAYED -> new FlightStatusV3("RESCHEDULED", "Flight departure or arrival rescheduled", timestamp);
            case IN_FLIGHT -> new FlightStatusV3("AIRBORNE", "Flight currently airborne", timestamp);
            case COMPLETED -> new FlightStatusV3("LANDED", "Flight completed", timestamp);
            case CANCELED -> new FlightStatusV3("ABORTED", "Flight operation canceled or Saga compensated", timestamp);
        };
    }
}
