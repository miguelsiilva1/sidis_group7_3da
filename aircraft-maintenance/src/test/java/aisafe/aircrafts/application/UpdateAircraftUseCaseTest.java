package aisafe.aircrafts.application;

import aisafe.aircrafts.application.dtos.AircraftResponse;
import aisafe.aircrafts.application.dtos.UpdateAircraftRequest;
import aisafe.aircrafts.domain.*;
import aisafe.aircrafts.domain.AircraftEvent.AircraftDetailsChanged;
import aisafe.aircrafts.domain.AircraftEvent.AircraftStatusChanged;
import aisafe.shared.domain.ConcurrencyException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class UpdateAircraftUseCaseTest {

    private final AircraftModelRepository aircraftModelRepository = mock(AircraftModelRepository.class);
    private final InMemoryAircraftEventStore eventStore = new InMemoryAircraftEventStore();
    private final UpdateAircraftUseCase updateAircraftUseCase = new UpdateAircraftUseCase(eventStore, aircraftModelRepository);

    private RegistrationNumber registrationNumber;
    private AircraftModel model;

    @BeforeEach
    void setUp() {
        registrationNumber = new RegistrationNumber("CS-TPA");
        model = new AircraftModel("A320", Manufacturer.AIRBUS, 26730.0, 6150.0, 833.0, null, 180);
        when(aircraftModelRepository.findByModelName("A320")).thenReturn(Optional.of(model));
        Aircraft aircraft = new Aircraft(AircraftStatus.AVAILABLE, LocalDate.of(2020, 1, 1), model, registrationNumber, 150, 5000.0, List.of());
        eventStore.append(registrationNumber, 0, List.of(AircraftState.registered(aircraft)));
    }

    @Test
    void ensureAircraftIsUpdatedSuccessfully() {
        UpdateAircraftRequest request = new UpdateAircraftRequest("A320", LocalDate.of(2021, 1, 1), 160, 5500.0, List.of("WiFi"), "INACTIVE");

        AircraftResponse response = updateAircraftUseCase.execute(registrationNumber, request, 1L);

        assertEquals(AircraftStatus.INACTIVE, response.status());
        assertEquals(160, response.seatCapacity());
        assertEquals(3L, response.version());
        assertEquals(List.of(new AircraftDetailsChanged("A320", LocalDate.of(2021, 1, 1), 160, 5500.0, List.of("WiFi")),
                        new AircraftStatusChanged(AircraftStatus.INACTIVE)),
                eventStore.eventsOf(registrationNumber).subList(1, 3));
    }

    @Test
    void ensureExceptionWhenAircraftNotFound() {
        UpdateAircraftRequest request = new UpdateAircraftRequest("A320", null, null, null, null, null);

        assertThrows(AircraftNotFoundException.class,
                () -> updateAircraftUseCase.execute(new RegistrationNumber("CS-TPZ"), request, 0L));
    }

    @Test
    void ensureExceptionWhenModelNotFound() {
        UpdateAircraftRequest request = new UpdateAircraftRequest("NON_EXISTENT", null, null, null, null, null);
        when(aircraftModelRepository.findByModelName("NON_EXISTENT")).thenReturn(Optional.empty());

        assertThrows(AircraftModelNotFoundException.class, () -> updateAircraftUseCase.execute(registrationNumber, request, 1L));
    }

    @Test
    void ensureExceptionOnConcurrencyMismatch() {
        UpdateAircraftRequest request = new UpdateAircraftRequest("A320", null, null, null, null, null);

        assertThrows(ConcurrencyException.class, () ->
                updateAircraftUseCase.execute(registrationNumber, request, 0L)); // the stream is at version 1
        assertEquals(1, eventStore.eventsOf(registrationNumber).size());
    }

    @Test
    void ensureExceptionWhenInvalidStatus() {
        UpdateAircraftRequest request = new UpdateAircraftRequest(null, null, null, null, null, "INVALID_STATUS");

        assertThrows(AircraftInvalidFieldException.class, () ->
                updateAircraftUseCase.execute(registrationNumber, request, 1L));
    }

    @Test
    void ensureBlankModelNameKeepsOriginalModel() {
        UpdateAircraftRequest request = new UpdateAircraftRequest("   ", null, null, null, null, null);

        AircraftResponse response = updateAircraftUseCase.execute(registrationNumber, request, 1L);

        assertNotNull(response);
        verify(aircraftModelRepository, never()).findByModelName("   ");
    }

    @Test
    void ensureBlankStatusKeepsOriginalStatus() {
        UpdateAircraftRequest request = new UpdateAircraftRequest(null, null, null, null, null, "   ");

        AircraftResponse response = updateAircraftUseCase.execute(registrationNumber, request, 1L);

        assertEquals(AircraftStatus.AVAILABLE, response.status());
    }

    @Test
    void ensureNoEventWhenNothingChanges() {
        UpdateAircraftRequest request = new UpdateAircraftRequest(null, null, null, null, null, null);

        AircraftResponse response = updateAircraftUseCase.execute(registrationNumber, request, 1L);

        assertEquals(1L, response.version());
        assertEquals(1, eventStore.eventsOf(registrationNumber).size());
    }
}
