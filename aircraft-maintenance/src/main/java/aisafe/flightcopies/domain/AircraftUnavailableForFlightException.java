package aisafe.flightcopies.domain;

import aisafe.shared.domain.ResourceInUseException;

/**
 * The aircraft of a newly scheduled flight cannot take it (step T3 refused: inactive or under
 * maintenance, too close to another of its flights, too many flights that day, or maintenance
 * planned in the window). Rejecting the copy makes flight-ops undo the scheduling (Saga compensation).
 */
public class AircraftUnavailableForFlightException extends ResourceInUseException {
    public AircraftUnavailableForFlightException(String registration) {
        super("Aircraft " + registration + " is not available for a new flight.");
    }

    public AircraftUnavailableForFlightException(String registration, String reason) {
        super("Aircraft " + registration + " is not available for this flight: " + reason);
    }
}
