package aisafe.aircrafts.application.dtos;

import aisafe.aircrafts.domain.AircraftState;
import aisafe.aircrafts.domain.AircraftStatus;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** An aircraft as it was at an instant, rebuilt from its events up to then. */
public record AircraftStateResponse(String registrationNumber, Instant at, long version, String modelName,
                                    LocalDate manufacturingDate, AircraftStatus status, int seatCapacity,
                                    double range, List<String> features) {

    public static AircraftStateResponse from(AircraftState state, long version, Instant at) {
        return new AircraftStateResponse(state.registration(), at, version, state.modelName(),
                state.manufacturingDate(), state.status(), state.seatCapacity(), state.range(), state.features());
    }
}
