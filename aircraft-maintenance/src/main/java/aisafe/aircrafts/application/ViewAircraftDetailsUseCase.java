package aisafe.aircrafts.application;

import aisafe.shared.application.UseCase;
import aisafe.aircrafts.application.dtos.ViewAircraftDetailsRequest;
import aisafe.aircrafts.application.dtos.AircraftResponse;
import aisafe.aircrafts.domain.Aircraft;
import aisafe.aircrafts.domain.AircraftEventStore;
import aisafe.aircrafts.domain.AircraftModelNotFoundException;
import aisafe.aircrafts.domain.AircraftModelRepository;
import aisafe.aircrafts.domain.AircraftNotFoundException;
import aisafe.aircrafts.domain.AircraftRepository;
import aisafe.aircrafts.domain.AircraftState;
import aisafe.aircrafts.domain.AircraftStream;
import aisafe.aircrafts.domain.RegistrationNumber;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;

/**
 * Use case for viewing the details of a specific aircraft.
 *
 * <p>Read from its event stream, the write model, so that every replica answers with the latest
 * change and the version an update will be checked against (the ETag). With the event store down,
 * from this replica's projection, which may be a little behind.</p>
 */
@UseCase(readOnly = true)
public class ViewAircraftDetailsUseCase {

    private static final Logger log = LoggerFactory.getLogger(ViewAircraftDetailsUseCase.class);

    private final AircraftEventStore eventStore;
    private final AircraftModelRepository modelRepository;
    private final AircraftRepository projection;

    public ViewAircraftDetailsUseCase(AircraftEventStore eventStore, AircraftModelRepository modelRepository,
                                      AircraftRepository projection) {
        this.eventStore = eventStore;
        this.modelRepository = modelRepository;
        this.projection = projection;
    }

    /**
     * Retrieves the details of an aircraft by its registration number.
     * @param request the request containing registration number of the aircraft to retrieve
     * @return a DTO containing the details of the aircraft
     */
    public AircraftResponse execute(ViewAircraftDetailsRequest request) {
        RegistrationNumber registrationNumber = request.registrationNumber();
        AircraftStream stream;
        try {
            stream = eventStore.load(registrationNumber);
        } catch (DataAccessException e) {
            log.warn("Event store unavailable, aircraft {} read from the projection: {}", registrationNumber.getNumber(), e.getMessage());
            return fromProjection(registrationNumber);
        }
        if (!stream.exists()) {
            throw notFound(registrationNumber);
        }
        AircraftState state = stream.state();
        Aircraft aircraft = state.toAircraft(modelRepository.findByModelName(state.modelName())
                .orElseThrow(() -> new AircraftModelNotFoundException("Aircraft model '" + state.modelName() + "' not found.")));
        return AircraftResponse.from(aircraft, stream.version());
    }

    private AircraftResponse fromProjection(RegistrationNumber registrationNumber) {
        Aircraft aircraft = projection.findByRegistrationNumber(registrationNumber)
                .orElseThrow(() -> notFound(registrationNumber));
        return AircraftResponse.from(aircraft, projection.findVersionFor(registrationNumber));
    }

    private static AircraftNotFoundException notFound(RegistrationNumber registrationNumber) {
        return new AircraftNotFoundException("Aircraft not found with registration: " + registrationNumber.getNumber());
    }
}
