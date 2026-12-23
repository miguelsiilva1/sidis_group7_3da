package aisafe.aircrafts.application;

import aisafe.aircrafts.application.dtos.AircraftStateResponse;
import aisafe.aircrafts.domain.AircraftEventStore;
import aisafe.aircrafts.domain.AircraftNotFoundException;
import aisafe.aircrafts.domain.AircraftStream;
import aisafe.aircrafts.domain.RegistrationNumber;
import aisafe.shared.application.UseCase;

import java.time.Instant;

/**
 * The state of an aircraft at an instant in the past (temporal query, Assignment 3 WP1 c): its
 * events up to that instant replayed, from the latest snapshot taken before it.
 */
@UseCase
public class ViewAircraftStateUseCase {

    private final AircraftEventStore eventStore;

    public ViewAircraftStateUseCase(AircraftEventStore eventStore) {
        this.eventStore = eventStore;
    }

    /** @param at the instant; null for now */
    public AircraftStateResponse execute(RegistrationNumber registration, Instant at) {
        Instant instant = at == null ? Instant.now() : at;
        AircraftStream stream = eventStore.loadAt(registration, instant);
        if (!stream.exists()) {
            throw new AircraftNotFoundException("Aircraft " + registration.getNumber() + " was not in the fleet at " + instant + ".");
        }
        return AircraftStateResponse.from(stream.state(), stream.version(), instant);
    }
}
