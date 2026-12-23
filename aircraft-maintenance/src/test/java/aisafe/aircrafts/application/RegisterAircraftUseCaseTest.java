package aisafe.aircrafts.application;

import aisafe.aircrafts.application.dtos.AircraftResponse;
import aisafe.aircrafts.application.dtos.RegisterAircraftRequest;
import aisafe.aircrafts.domain.*;
import aisafe.aircrafts.domain.AircraftEvent.AircraftRegistered;
import aisafe.aircrafts.domain.AircraftEvent.AircraftRemoved;
import aisafe.shared.domain.DuplicateResourceException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RegisterAircraftUseCaseTest {

    private static final RegistrationNumber CS_TPA = new RegistrationNumber("CS-TPA");

    private final AircraftModelRepository modelRepository = mock(AircraftModelRepository.class);
    private final InMemoryAircraftEventStore eventStore = new InMemoryAircraftEventStore();
    private final RegisterAircraftUseCase registerAircraft = new RegisterAircraftUseCase(eventStore, modelRepository);

    private AircraftModel model;
    private RegisterAircraftRequest request;

    @BeforeEach
    void setUp() {
        model = new AircraftModel("A320", Manufacturer.AIRBUS, 26730.0, 6150.0, 833.0, null, 180);
        request = new RegisterAircraftRequest("CS-TPA", "A320", LocalDate.of(2020, 1, 1), 150, 5000.0, "AVAILABLE", List.of());
    }

    @Test
    void ensureAircraftIsRegisteredSuccessfully() {
        when(modelRepository.findByModelName("A320")).thenReturn(Optional.of(model));

        AircraftResponse response = registerAircraft.execute(request);

        assertEquals("CS-TPA", response.registrationNumber());
        assertEquals(1L, response.version());
        assertEquals(List.of(new AircraftRegistered("A320", LocalDate.of(2020, 1, 1), AircraftStatus.AVAILABLE, 150, 5000.0, List.of())),
                eventStore.eventsOf(CS_TPA));
    }

    @Test
    void ensureExceptionWhenModelNotFound() {
        when(modelRepository.findByModelName("A320")).thenReturn(Optional.empty());

        assertThrows(AircraftInvalidFieldException.class, () -> registerAircraft.execute(request));
        assertTrue(eventStore.eventsOf(CS_TPA).isEmpty());
    }

    @Test
    void ensureExceptionWhenRegistrationAlreadyExists() {
        when(modelRepository.findByModelName("A320")).thenReturn(Optional.of(model));
        registerAircraft.execute(request);

        assertThrows(DuplicateResourceException.class, () -> registerAircraft.execute(request));
        assertEquals(1, eventStore.eventsOf(CS_TPA).size());
    }

    @Test
    void ensureRemovedAircraftCanBeRegisteredAgainInTheSameStream() {
        when(modelRepository.findByModelName("A320")).thenReturn(Optional.of(model));
        registerAircraft.execute(request);
        eventStore.append(CS_TPA, 1, List.of(new AircraftRemoved()));

        AircraftResponse response = registerAircraft.execute(request);

        assertEquals(3L, response.version());
        assertTrue(eventStore.load(CS_TPA).exists());
    }

    @Test
    void ensureExceptionWhenSeatCapacityExceedsModel() {
        request = new RegisterAircraftRequest("CS-TPA", "A320", LocalDate.of(2020, 1, 1), 200, 5000.0, "AVAILABLE", List.of());
        when(modelRepository.findByModelName("A320")).thenReturn(Optional.of(model));

        assertThrows(AircraftInvalidFieldException.class, () -> registerAircraft.execute(request));
    }

    @Test
    void ensureExceptionWhenInvalidStatus() {
        RegisterAircraftRequest bogusRequest = new RegisterAircraftRequest("CS-TPA", "A320", LocalDate.of(2020, 1, 1), 150, 5000.0, "BOGUS", List.of());
        when(modelRepository.findByModelName("A320")).thenReturn(Optional.of(model));

        assertThrows(AircraftInvalidFieldException.class, () -> registerAircraft.execute(bogusRequest));
        assertTrue(eventStore.eventsOf(CS_TPA).isEmpty());
    }
}
