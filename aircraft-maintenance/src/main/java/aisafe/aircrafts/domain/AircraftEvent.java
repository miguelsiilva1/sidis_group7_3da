package aisafe.aircrafts.domain;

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
}
