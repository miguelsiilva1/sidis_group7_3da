package aisafe.flights.application;

import aisafe.flights.domain.FlightStatus;
import aisafe.flights.domain.ScheduledFlight;
import aisafe.shared.application.Versioned;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * Every scheduled flight, whichever replica holds it. Scheduled flights are partitioned
 * between the replicas, so listings, reports and checks over flights read through this port
 * instead of the local repository.
 */
public interface FlightsAcrossReplicas {

    /** Every flight once (its newest version), with that version. */
    List<Versioned<ScheduledFlight>> findAll();

    /**
     * Checks whether any non-canceled flight for {@code aircraftId} overlaps {@code [departure, arrival)}.
     * Implementations backed by a read model can override this to avoid loading and parsing every flight.
     */
    default boolean hasOverlappingFlight(String aircraftId, OffsetDateTime departure, OffsetDateTime arrival) {
        return findAll().stream()
                .map(Versioned::value)
                .filter(f -> f.getAircraftRegistrationNumber().getNumber().equalsIgnoreCase(aircraftId))
                .filter(f -> f.getStatus() != FlightStatus.CANCELED)
                .anyMatch(f -> f.getDepartureDateTime().isBefore(arrival)
                        && f.getArrivalDateTime().isAfter(departure));
    }
}
