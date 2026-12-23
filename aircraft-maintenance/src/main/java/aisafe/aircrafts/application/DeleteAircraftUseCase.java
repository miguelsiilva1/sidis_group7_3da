package aisafe.aircrafts.application;

import aisafe.flightcopies.application.FlightCopiesAcrossReplicas;
import aisafe.maintenance.application.MaintenanceRecordsAcrossReplicas;
import aisafe.shared.application.UseCase;
import aisafe.aircrafts.domain.AircraftEvent.AircraftRemoved;
import aisafe.aircrafts.domain.AircraftEventStore;
import aisafe.aircrafts.domain.AircraftNotFoundException;
import aisafe.aircrafts.domain.AircraftStream;
import aisafe.aircrafts.domain.RegistrationNumber;
import aisafe.shared.domain.ResourceInUseException;

import java.util.List;

/**
 * Use case for deleting an existing aircraft from the system.
 */
@UseCase
public class DeleteAircraftUseCase {
    private final AircraftEventStore eventStore;
    private final MaintenanceRecordsAcrossReplicas records;
    private final FlightCopiesAcrossReplicas flights;

    public DeleteAircraftUseCase(AircraftEventStore eventStore,
                                 MaintenanceRecordsAcrossReplicas records,
                                 FlightCopiesAcrossReplicas flights) {
        this.eventStore = eventStore;
        this.records = records;
        this.flights = flights;
    }

    /**
     * Removes the aircraft with the specified registration number from the fleet
     * ({@code AircraftRemoved}: its stream and history stay).
     * @param registration The registration number of the aircraft to delete.
     */
    public void execute(RegistrationNumber registration) {
        AircraftStream stream = eventStore.load(registration);
        if (!stream.exists()) {
            throw new AircraftNotFoundException("Aircraft not found with registration: " + registration.getNumber());
        }

        // Flight copies and records are partitioned: look on every replica
        if (flights.findAll().stream().anyMatch(f -> f.getAircraftRegistrationNumber().equals(registration))) {
            throw new ResourceInUseException("Cannot delete aircraft because it is assigned to scheduled flights.");
        }

        if (records.findAll().stream().anyMatch(v -> v.value().getAircraftRegistration().equals(registration))) {
            throw new ResourceInUseException("Cannot delete aircraft because it has maintenance records.");
        }

        eventStore.append(registration, stream.version(), List.of(new AircraftRemoved()));
    }
}
