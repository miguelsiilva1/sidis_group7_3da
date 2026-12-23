package aisafe.aircrafts.application;

import aisafe.aircrafts.domain.*;
import aisafe.flightcopies.application.FlightCopiesAcrossReplicas;
import aisafe.flightcopies.domain.FlightCopy;
import aisafe.flightcopies.domain.FlightCopyStatus;
import aisafe.maintenance.application.MaintenanceRecordsAcrossReplicas;
import aisafe.maintenance.domain.*;
import aisafe.shared.application.Versioned;
import aisafe.shared.domain.ResourceInUseException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import aisafe.aircrafts.domain.AircraftEvent.AircraftRemoved;
import aisafe.aircrafts.domain.AircraftState;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DeleteAircraftUseCaseTest {

    @Spy
    private InMemoryAircraftEventStore eventStore = new InMemoryAircraftEventStore();

    @Mock
    private MaintenanceRecordsAcrossReplicas records;

    @Mock
    private FlightCopiesAcrossReplicas flights;

    @InjectMocks
    private DeleteAircraftUseCase deleteAircraftUseCase;

    private RegistrationNumber registrationNumber;
    private Aircraft aircraft;

    @BeforeEach
    void setUp() {
        registrationNumber = new RegistrationNumber("CS-TPA");
        AircraftModel model = new AircraftModel("A320", Manufacturer.AIRBUS, 26730.0, 6150.0, 833.0, null, 180);
        aircraft = new Aircraft(AircraftStatus.AVAILABLE, LocalDate.of(2020, 1, 1), model, registrationNumber, 150, 5000.0, List.of());
        eventStore.append(registrationNumber, 0, List.of(AircraftState.registered(aircraft)));
    }

    private static FlightCopy flightOf(String registration) {
        OffsetDateTime departure = OffsetDateTime.of(2025, 1, 1, 8, 0, 0, 0, ZoneOffset.UTC);
        return new FlightCopy("F1", departure, departure.plusHours(2), FlightCopyStatus.SCHEDULED, "OPO", "LIS",
                new RegistrationNumber(registration), 1);
    }

    private static Versioned<MaintenanceRecord> recordOf(String registration) {
        MaintenancePart part = new MaintenancePart("P001", "Part1", "Desc1", 10, 2, MaintenanceComponent.ENGINE);
        MaintenanceTemplate template = new MaintenanceTemplate("T1", MaintenanceType.INSPECTION, List.of(new ModelName("A320")), List.of("Check1"), 100, 30);
        return new Versioned<>(new MaintenanceRecord(UUID.randomUUID(), "Check", LocalDateTime.of(2025, 1, 1, 8, 0), 4,
                List.of(part), "", template, MaintenanceStatus.PLANNED, Set.of(MaintenanceComponent.ENGINE),
                new RegistrationNumber(registration), BigDecimal.TEN, null), 0L);
    }

    @Test
    void ensureAircraftIsDeletedSuccessfully() {
        when(flights.findAll()).thenReturn(List.of(flightOf("CS-TPB")));
        when(records.findAll()).thenReturn(List.of(recordOf("CS-TPB")));

        assertDoesNotThrow(() -> deleteAircraftUseCase.execute(registrationNumber));
        assertEquals(new AircraftRemoved(), eventStore.eventsOf(registrationNumber).getLast());
        assertFalse(eventStore.load(registrationNumber).exists());
    }

    @Test
    void ensureExceptionWhenAircraftNotFound() {
        assertThrows(AircraftNotFoundException.class, () -> deleteAircraftUseCase.execute(new RegistrationNumber("CS-TPZ")));
    }

    @Test
    void ensureExceptionWhenAircraftInUseByFlights() {
        when(flights.findAll()).thenReturn(List.of(flightOf("CS-TPA")));

        assertThrows(ResourceInUseException.class, () -> deleteAircraftUseCase.execute(registrationNumber));
        assertEquals(1, eventStore.eventsOf(registrationNumber).size());
    }

    @Test
    void ensureExceptionWhenAircraftInUseByMaintenance() {
        when(flights.findAll()).thenReturn(List.of());
        when(records.findAll()).thenReturn(List.of(recordOf("CS-TPA")));

        assertThrows(ResourceInUseException.class, () -> deleteAircraftUseCase.execute(registrationNumber));
        assertEquals(1, eventStore.eventsOf(registrationNumber).size());
    }
}
