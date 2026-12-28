package aisafe.aircrafts.application;

import aisafe.aircrafts.application.dtos.AircraftResponse;
import aisafe.aircrafts.application.dtos.ViewAircraftDetailsRequest;
import aisafe.aircrafts.domain.Aircraft;
import aisafe.aircrafts.domain.AircraftEvent;
import aisafe.aircrafts.domain.AircraftEventStore;
import aisafe.aircrafts.domain.AircraftModel;
import aisafe.aircrafts.domain.AircraftModelRepository;
import aisafe.aircrafts.domain.AircraftNotFoundException;
import aisafe.aircrafts.domain.AircraftRepository;
import aisafe.aircrafts.domain.AircraftState;
import aisafe.aircrafts.domain.AircraftStatus;
import aisafe.aircrafts.domain.Manufacturer;
import aisafe.aircrafts.domain.RegistrationNumber;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ViewAircraftDetailsUseCaseTest {

    private final RegistrationNumber registrationNumber = new RegistrationNumber("CS-TPA");
    private final AircraftModel model = new AircraftModel("A320", Manufacturer.AIRBUS, 26730.0, 6150.0, 833.0, null, 180);
    private final Aircraft aircraft = new Aircraft(AircraftStatus.AVAILABLE, LocalDate.of(2020, 1, 1), model,
            registrationNumber, 150, 5000.0, List.of("WiFi"));

    private InMemoryAircraftEventStore eventStore;
    private AircraftModelRepository modelRepository;
    private AircraftRepository projection;
    private ViewAircraftDetailsUseCase useCase;

    @BeforeEach
    void setUp() {
        eventStore = new InMemoryAircraftEventStore();
        modelRepository = mock(AircraftModelRepository.class);
        when(modelRepository.findByModelName("A320")).thenReturn(Optional.of(model));
        projection = mock(AircraftRepository.class);
        useCase = new ViewAircraftDetailsUseCase(eventStore, modelRepository, projection);
    }

    @Test
    void ensureTheAircraftAndItsVersionComeFromTheStream() {
        eventStore.append(registrationNumber, 0, List.of(AircraftState.registered(aircraft),
                new AircraftEvent.AircraftStatusChanged(AircraftStatus.UNDER_MAINTENANCE)));

        AircraftResponse response = useCase.execute(new ViewAircraftDetailsRequest(registrationNumber));

        assertEquals("CS-TPA", response.registrationNumber());
        assertEquals("A320", response.model());
        assertEquals(AircraftStatus.UNDER_MAINTENANCE, response.status());
        assertEquals(2L, response.version());
    }

    @Test
    void ensureExceptionWhenAircraftNotFound() {
        assertThrows(AircraftNotFoundException.class, () -> useCase.execute(new ViewAircraftDetailsRequest(registrationNumber)));
    }

    @Test
    void ensureARemovedAircraftIsNotFound() {
        eventStore.append(registrationNumber, 0, List.of(AircraftState.registered(aircraft), new AircraftEvent.AircraftRemoved()));

        assertThrows(AircraftNotFoundException.class, () -> useCase.execute(new ViewAircraftDetailsRequest(registrationNumber)));
    }

    @Test
    void ensureTheProjectionAnswersWhenTheEventStoreIsDown() {
        AircraftEventStore down = mock(AircraftEventStore.class);
        when(down.load(registrationNumber)).thenThrow(new DataAccessResourceFailureException("connection refused"));
        when(projection.findByRegistrationNumber(registrationNumber)).thenReturn(Optional.of(aircraft));
        when(projection.findVersionFor(registrationNumber)).thenReturn(3L);

        AircraftResponse response = new ViewAircraftDetailsUseCase(down, modelRepository, projection)
                .execute(new ViewAircraftDetailsRequest(registrationNumber));

        assertEquals("CS-TPA", response.registrationNumber());
        assertEquals(3L, response.version());
    }
}
