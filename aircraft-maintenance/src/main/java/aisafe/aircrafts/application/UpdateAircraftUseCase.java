package aisafe.aircrafts.application;

import aisafe.aircrafts.application.dtos.UpdateAircraftRequest;
import aisafe.aircrafts.application.dtos.AircraftResponse;
import aisafe.aircrafts.domain.*;
import aisafe.shared.application.UseCase;
import aisafe.shared.domain.ConcurrencyException;

import java.util.List;

/**
 * Use case for updating the details of an existing aircraft in the system.
 */
@UseCase
public class UpdateAircraftUseCase {

    private final AircraftEventStore eventStore;
    private final AircraftModelRepository aircraftModelRepository;

    public UpdateAircraftUseCase(AircraftEventStore eventStore, AircraftModelRepository aircraftModelRepository) {
        this.eventStore = eventStore;
        this.aircraftModelRepository = aircraftModelRepository;
    }

    public AircraftResponse execute(RegistrationNumber registration, UpdateAircraftRequest request, Long clientVersion) {

        AircraftStream stream = eventStore.load(registration);
        if (!stream.exists()) {
            throw new AircraftNotFoundException("Aircraft with registration " + registration.getNumber() + " not found.");
        }
        // The ETag is the stream's version; the append below checks it again in the event store
        if (!Long.valueOf(stream.version()).equals(clientVersion)) {
            throw new ConcurrencyException("The aircraft has been updated by another user. Please refresh and try again.");
        }
        AircraftState current = stream.state();
        Aircraft aircraft = current.toAircraft(aircraftModelRepository.findByModelName(current.modelName())
                .orElseThrow(() -> new AircraftModelNotFoundException("Aircraft model '" + current.modelName() + "' not found.")));

        AircraftModel targetModel = aircraft.getModel();
        if (request.modelName() != null && !request.modelName().isBlank()) {
            targetModel = aircraftModelRepository.findByModelName(request.modelName())
                    .orElseThrow(() -> new AircraftModelNotFoundException("Aircraft model '" + request.modelName() + "' not found."));
        }

        AircraftStatus targetStatus = aircraft.getStatus();
        if (request.status() != null && !request.status().isBlank()) {
            if (!AircraftStatus.isValid(request.status())) {
                throw new AircraftInvalidFieldException("Invalid status value: " + request.status());
            }
            targetStatus = AircraftStatus.valueOf(request.status().toUpperCase());
        }

        aircraft.updateDetails(
                targetModel,
                request.manufacturingDate(),
                request.seatCapacity(),
                request.range(),
                request.features(),
                targetStatus
        );

        List<AircraftEvent> changes = current.changesTo(aircraft);
        long newVersion = changes.isEmpty() ? stream.version()
                : eventStore.append(registration, stream.version(), changes).version();

        return AircraftResponse.from(aircraft, newVersion);
    }
}