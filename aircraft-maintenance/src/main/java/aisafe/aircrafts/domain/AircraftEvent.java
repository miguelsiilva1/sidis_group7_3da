package aisafe.aircrafts.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Something that happened to one aircraft (Assignment 3, WP1 c). These events are all that is
 * stored about an aircraft: its state is never updated in place but derived from its stream of
 * events ({@link AircraftState}).
 *
 * <p>Each event is stored with a schema version. A later change to an event's fields gets a new
 * schema version, and the events already stored are converted when read (upcasting), so this
 * code only ever sees the newest shape.</p>
 */
public sealed interface AircraftEvent {

    /** The aircraft joined the fleet, or joined it again after being removed. */
    record AircraftRegistered(String modelName, LocalDate manufacturingDate, AircraftStatus status,
                              int seatCapacity, double range, List<String> features) implements AircraftEvent {
        public AircraftRegistered {
            features = features == null ? List.of() : List.copyOf(features);
        }
    }

    /** New details (all of them, not only those that changed). */
    record AircraftDetailsChanged(String modelName, LocalDate manufacturingDate, int seatCapacity,
                                  double range, List<String> features) implements AircraftEvent {
        public AircraftDetailsChanged {
            features = features == null ? List.of() : List.copyOf(features);
        }
    }

    record AircraftStatusChanged(AircraftStatus status) implements AircraftEvent {
    }

    /** The aircraft left the fleet. Its stream stays: it is history, and the audit trail. */
    record AircraftRemoved() implements AircraftEvent {
    }

    /**
     * What the aircraft is booked for ({@link AircraftSchedule}): these change neither its details nor
     * its status, so the {@code aircraft.*} events of Assignment 2 do not carry them.
     */
    sealed interface ScheduleEvent extends AircraftEvent {
    }

    /** Step T3 of the SFO Saga: the aircraft is reserved for this flight's window. */
    record AircraftReserved(String flightId, Instant departure, Instant arrival) implements ScheduleEvent {
    }

    /** Step T3 refused, and why: kept so that the flight asking again gets the same answer. */
    record AircraftReservationRefused(String flightId, Instant departure, Instant arrival, String reason)
            implements ScheduleEvent {
    }

    /**
     * The flight no longer needs the aircraft (compensation of T3, or the flight was canceled). Also
     * when it never had it: a reservation of this flight arriving later is then refused.
     */
    record AircraftReleased(String flightId) implements ScheduleEvent {
    }

    /** A maintenance record of the aircraft is planned or in progress in this window. */
    record MaintenanceWindowSet(String recordId, Instant start, Instant end) implements ScheduleEvent {
    }

    /** The maintenance record is no longer planned (completed, canceled or deleted). */
    record MaintenanceWindowCleared(String recordId) implements ScheduleEvent {
    }
}
