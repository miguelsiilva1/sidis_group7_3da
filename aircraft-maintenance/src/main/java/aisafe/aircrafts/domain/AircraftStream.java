package aisafe.aircrafts.domain;

/**
 * One aircraft's stream as read from the event store: the state after its events, and the
 * version of the last one (0 and no state when the stream has no event yet). The version is the
 * expected version of the next append, and the aircraft's ETag.
 */
public record AircraftStream(RegistrationNumber registration, AircraftState state, long version) {

    public static AircraftStream empty(RegistrationNumber registration) {
        return new AircraftStream(registration, null, 0);
    }

    /** Registered and not removed. */
    public boolean exists() {
        return state != null && !state.removed();
    }
}
