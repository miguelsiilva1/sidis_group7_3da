package aisafe.aircrafts.application;

import aisafe.shared.application.UseCase;
import aisafe.aircrafts.application.dtos.RegisterAircraftRequest;
import aisafe.aircrafts.application.dtos.AircraftResponse;
import aisafe.aircrafts.domain.*;
import aisafe.shared.domain.DuplicateResourceException;

import java.util.List;

/**
 * Use case for registering a new aircraft in the system.
 * Validates input data, checks for duplicates, and appends {@code AircraftRegistered} to the
 * aircraft's stream in the event store.
 * Returns a DTO with the details of the newly registered aircraft.
 */
@UseCase
public class RegisterAircraftUseCase {

    private final AircraftEventStore eventStore;
    private final AircraftModelRepository modelRepository;

    public RegisterAircraftUseCase(AircraftEventStore eventStore, AircraftModelRepository modelRepository) {
        this.eventStore = eventStore;
        this.modelRepository = modelRepository;
    }

    /**
     * Registers a new aircraft based on the provided request.
     * Validates that the registration number is unique, the model exists, and that the status and seat capacity are valid.
     * Then creates and saves the new aircraft.
     * @param request the details of the aircraft to register
     * @return a DTO containing the details of the newly registered aircraft
     */
    public AircraftResponse execute(RegisterAircraftRequest request) {
        AircraftModel model = modelRepository.findByModelName(request.modelName())
                .orElseThrow(() -> new AircraftInvalidFieldException("Invalid Model Name: " + request.modelName()));

        RegistrationNumber regNum = new RegistrationNumber(request.registrationNumber());

        // The event store is shared by every replica: it alone says whether the registration is taken.
        // Two replicas registering it at once both expect the same version: only one append succeeds.
        AircraftStream stream = eventStore.load(regNum);
        if (stream.exists()) {
            throw new DuplicateResourceException("Registration number already exists");
        }
        if (!AircraftStatus.isValid(request.status())) {
            throw new AircraftInvalidFieldException("Invalid status value: " + request.status());
        }
        if (request.seatCapacity() > model.getMaximumSeatingCapacity()) {
            throw new AircraftInvalidFieldException("Seat capacity cannot exceed model's maximum seating capacity");
        }
        Aircraft aircraft = new Aircraft(
                AircraftStatus.valueOf(request.status().toUpperCase()),
                request.manufacturingDate(),
                model,
                regNum,
                request.seatCapacity(),
                request.range(),
                request.features()
        );
        AircraftStream registered = eventStore.append(regNum, stream.version(), List.of(AircraftState.registered(aircraft)));
        return AircraftResponse.from(aircraft, registered.version());
    }
}