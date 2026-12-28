package aisafe.aircrafts.application;

import aisafe.aircrafts.application.dtos.AircraftEventResponse;
import aisafe.aircrafts.domain.AircraftEventStore;
import aisafe.aircrafts.domain.AircraftNotFoundException;
import aisafe.aircrafts.domain.RegistrationNumber;
import aisafe.shared.application.UseCase;

import java.util.List;

/** Every event of an aircraft, oldest first, with who caused each one (the audit trail). */
@UseCase
public class ViewAircraftHistoryUseCase {

    private final AircraftEventStore eventStore;

    public ViewAircraftHistoryUseCase(AircraftEventStore eventStore) {
        this.eventStore = eventStore;
    }

    public List<AircraftEventResponse> execute(RegistrationNumber registration) {
        List<AircraftEventResponse> events = eventStore.history(registration).stream()
                .map(AircraftEventResponse::from)
                .toList();
        if (events.isEmpty()) {
            throw new AircraftNotFoundException("Aircraft " + registration.getNumber() + " has no events.");
        }
        return events;
    }
}
