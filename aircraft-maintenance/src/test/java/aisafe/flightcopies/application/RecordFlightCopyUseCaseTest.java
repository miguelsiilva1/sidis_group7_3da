package aisafe.flightcopies.application;

import aisafe.aircrafts.application.InMemoryAircraftEventStore;
import aisafe.aircrafts.domain.AircraftEvent;
import aisafe.aircrafts.domain.AircraftEvent.AircraftRegistered;
import aisafe.aircrafts.domain.AircraftEvent.AircraftReleased;
import aisafe.aircrafts.domain.AircraftEvent.AircraftReservationRefused;
import aisafe.aircrafts.domain.AircraftEvent.AircraftReserved;
import aisafe.aircrafts.domain.AircraftEvent.MaintenanceWindowSet;
import aisafe.aircrafts.domain.AircraftNotFoundException;
import aisafe.aircrafts.domain.AircraftStatus;
import aisafe.aircrafts.domain.AircraftStream;
import aisafe.aircrafts.domain.RegistrationNumber;
import aisafe.flightcopies.application.dtos.FlightCopyResponse;
import aisafe.flightcopies.application.dtos.RecordFlightCopyRequest;
import aisafe.flightcopies.domain.AircraftUnavailableForFlightException;
import aisafe.flightcopies.domain.FlightCopy;
import aisafe.flightcopies.domain.FlightCopyRepository;
import aisafe.flightcopies.domain.FlightCopyStatus;
import aisafe.shared.domain.DomainException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Step T3 of the SFO Saga, and its compensation, on the aircraft's event stream. */
class RecordFlightCopyUseCaseTest {

    private static final OffsetDateTime DAY = OffsetDateTime.of(2027, 3, 15, 0, 0, 0, 0, ZoneOffset.UTC);
    private static final RegistrationNumber REGISTRATION = new RegistrationNumber("CS-TKA");

    private final Map<String, FlightCopy> copies = new HashMap<>();
    private InMemoryAircraftEventStore eventStore;
    private RecordFlightCopyUseCase useCase;

    @BeforeEach
    void setUp() {
        FlightCopyRepository flightCopyRepository = mock(FlightCopyRepository.class);
        when(flightCopyRepository.findById(any())).thenAnswer(inv -> Optional.ofNullable(copies.get(inv.<String>getArgument(0))));
        when(flightCopyRepository.save(any())).thenAnswer(inv -> {
            FlightCopy copy = inv.getArgument(0);
            copies.put(copy.getId(), copy);
            return copy;
        });
        eventStore = new InMemoryAircraftEventStore();
        useCase = new RecordFlightCopyUseCase(flightCopyRepository, eventStore);
    }

    private void aircraft(AircraftStatus status) {
        eventStore.append(REGISTRATION, 0, List.of(
                new AircraftRegistered("A320", LocalDate.of(2020, 1, 1), status, 150, 5000.0, List.of())));
    }

    /** Flight {@code id} from {@code hour}:{@code minute} for one hour, on 15 March 2027 (UTC). */
    private static RecordFlightCopyRequest flight(String id, int hour, int minute, String status, long version) {
        OffsetDateTime departure = DAY.plusHours(hour).plusMinutes(minute);
        return new RecordFlightCopyRequest(id, departure, departure.plusHours(1), status, "lis", "opo", "cs-tka", version);
    }

    private static RecordFlightCopyRequest flight(String id, int hour, int minute) {
        return flight(id, hour, minute, "SCHEDULED", 1);
    }

    private List<AircraftEvent> events() {
        return eventStore.eventsOf(REGISTRATION);
    }

    private AircraftEvent lastEvent() {
        return events().getLast();
    }

    @Test
    void ensureANewFlightReservesTheAircraftAndIsStored() {
        aircraft(AircraftStatus.AVAILABLE);

        FlightCopyResponse response = useCase.execute(flight("f-1", 10, 0));

        assertEquals("SCHEDULED", response.status());
        assertEquals("LIS", response.originIataCode());
        AircraftReserved reserved = assertInstanceOf(AircraftReserved.class, lastEvent());
        assertEquals("f-1", reserved.flightId());
        assertEquals(DAY.plusHours(10).toInstant(), reserved.departure());
        assertTrue(copies.containsKey("f-1"));
    }

    @Test
    void ensureAFlightForAnUnknownAircraftIsRejected() {
        assertThrows(AircraftNotFoundException.class, () -> useCase.execute(flight("f-1", 10, 0)));
        assertTrue(copies.isEmpty());
    }

    @Test
    void ensureAFlightForAnAircraftUnderMaintenanceIsRefusedAndTheRefusalKept() {
        aircraft(AircraftStatus.UNDER_MAINTENANCE);

        assertThrows(AircraftUnavailableForFlightException.class, () -> useCase.execute(flight("f-1", 10, 0)));

        assertInstanceOf(AircraftReservationRefused.class, lastEvent());
        assertTrue(copies.isEmpty());
    }

    @Test
    void ensureTheTurnaroundOf37MinutesIsKept() {
        aircraft(AircraftStatus.AVAILABLE);
        useCase.execute(flight("f-1", 10, 0)); // 10:00 to 11:00

        AircraftUnavailableForFlightException tooClose = assertThrows(AircraftUnavailableForFlightException.class,
                () -> useCase.execute(flight("f-2", 11, 36)));
        assertTrue(tooClose.getMessage().contains("37 minutes"), tooClose.getMessage());
        assertThrows(AircraftUnavailableForFlightException.class, () -> useCase.execute(flight("f-3", 8, 24)));

        useCase.execute(flight("f-4", 11, 37));
        useCase.execute(flight("f-5", 8, 23)); // arrives at 9:23, 37 minutes before 10:00
        assertInstanceOf(AircraftReserved.class, lastEvent());
    }

    @Test
    void ensureAFifthFlightOnTheSameUtcDayIsRefused() {
        aircraft(AircraftStatus.AVAILABLE);
        useCase.execute(flight("f-1", 6, 0));
        useCase.execute(flight("f-2", 9, 0));
        useCase.execute(flight("f-3", 12, 0));
        useCase.execute(flight("f-4", 15, 0));

        AircraftUnavailableForFlightException fifth = assertThrows(AircraftUnavailableForFlightException.class,
                () -> useCase.execute(flight("f-5", 18, 0)));
        assertTrue(fifth.getMessage().contains("4 flights on 2027-03-15"), fifth.getMessage());

        useCase.execute(flight("f-6", 24, 0)); // 00:00 UTC of the next day
        assertInstanceOf(AircraftReserved.class, lastEvent());
    }

    @Test
    void ensureAReleasedFlightNoLongerCountsForTheDay() {
        aircraft(AircraftStatus.AVAILABLE);
        useCase.execute(flight("f-1", 6, 0));
        useCase.execute(flight("f-2", 9, 0));
        useCase.execute(flight("f-3", 12, 0));
        useCase.execute(flight("f-4", 15, 0));

        useCase.execute(flight("f-4", 15, 0, "CANCELED", 2));
        useCase.execute(flight("f-5", 18, 0));

        assertInstanceOf(AircraftReserved.class, lastEvent());
    }

    @Test
    void ensureAFlightDuringPlannedMaintenanceIsRefused() {
        aircraft(AircraftStatus.AVAILABLE);
        eventStore.append(REGISTRATION, 1, List.of(new MaintenanceWindowSet("m-1",
                DAY.plusHours(10).plusMinutes(30).toInstant(), DAY.plusHours(12).toInstant())));

        AircraftUnavailableForFlightException refused = assertThrows(AircraftUnavailableForFlightException.class,
                () -> useCase.execute(flight("f-1", 10, 0)));
        assertTrue(refused.getMessage().contains("Maintenance m-1"), refused.getMessage());

        useCase.execute(flight("f-2", 12, 0)); // the maintenance ends at 12:00
        assertInstanceOf(AircraftReserved.class, lastEvent());
    }

    @Test
    void ensureARepeatedReservationChangesNothing() {
        aircraft(AircraftStatus.AVAILABLE);
        FlightCopyResponse first = useCase.execute(flight("f-1", 10, 0));
        int events = events().size();

        FlightCopyResponse again = useCase.execute(flight("f-1", 10, 0));

        assertEquals(first, again);
        assertEquals(events, events().size());
    }

    @Test
    void ensureARepeatedRefusalGetsTheSameAnswerAndChangesNothing() {
        aircraft(AircraftStatus.AVAILABLE);
        useCase.execute(flight("f-1", 10, 0));
        AircraftUnavailableForFlightException first = assertThrows(AircraftUnavailableForFlightException.class,
                () -> useCase.execute(flight("f-2", 10, 30)));
        int events = events().size();

        useCase.execute(flight("f-1", 10, 0, "CANCELED", 2)); // the first flight leaves the window free
        AircraftUnavailableForFlightException again = assertThrows(AircraftUnavailableForFlightException.class,
                () -> useCase.execute(flight("f-2", 10, 30)));

        assertEquals(first.getMessage(), again.getMessage());
        assertEquals(events + 1, events().size()); // only the release
    }

    @Test
    void ensureARepeatedReleaseChangesNothing() {
        aircraft(AircraftStatus.AVAILABLE);
        useCase.execute(flight("f-1", 10, 0));
        useCase.execute(flight("f-1", 10, 0, "CANCELED", 2));
        int events = events().size();

        useCase.execute(flight("f-1", 10, 0, "CANCELED", 2));

        assertEquals(events, events().size());
        assertInstanceOf(AircraftReleased.class, lastEvent());
    }

    @Test
    void ensureAReleaseArrivingBeforeItsReservationKeepsTheReservationFromBeingTaken() {
        aircraft(AircraftStatus.AVAILABLE);

        useCase.execute(flight("f-1", 10, 0, "CANCELED", 2)); // the compensation came first
        assertInstanceOf(AircraftReleased.class, lastEvent());
        copies.clear(); // even on a replica that did not store the canceled copy

        assertThrows(AircraftUnavailableForFlightException.class, () -> useCase.execute(flight("f-1", 10, 0)));
        useCase.execute(flight("f-2", 10, 0));
        assertInstanceOf(AircraftReserved.class, lastEvent());
    }

    @Test
    void ensureACanceledCopyOfAnUnknownAircraftIsStored() {
        assertEquals("CANCELED", useCase.execute(flight("f-1", 10, 0, "CANCELED", 2)).status());
        assertTrue(events().isEmpty());
    }

    @Test
    void ensureAFlightThatAlreadyFlewIsRecordedWithoutChecksAndCounts() {
        aircraft(AircraftStatus.UNDER_MAINTENANCE);

        assertEquals("COMPLETED", useCase.execute(flight("f-1", 10, 0, "COMPLETED", 1)).status());
        assertInstanceOf(AircraftReserved.class, lastEvent());
        assertEquals(1, events().stream().filter(AircraftReserved.class::isInstance).count());

        useCase.execute(flight("f-1", 10, 0, "COMPLETED", 1));
        assertEquals(2, events().size()); // the same copy again records nothing
    }

    @Test
    void ensureAnOlderCopyChangesNothing() {
        aircraft(AircraftStatus.AVAILABLE);
        copies.put("f-1", new FlightCopy("f-1", DAY.plusHours(10), DAY.plusHours(11), FlightCopyStatus.COMPLETED,
                "LIS", "OPO", REGISTRATION, 5));

        assertEquals("COMPLETED", useCase.execute(flight("f-1", 10, 0, "SCHEDULED", 4)).status());
        assertEquals(1, events().size());
    }

    @Test
    void ensureTwoOverlappingFlightsAskingAtOnceAreNotBothReserved() {
        aircraft(AircraftStatus.AVAILABLE);
        // f-2 is decided by another replica between this one reading the stream and appending to it
        InMemoryAircraftEventStore racing = new InMemoryAircraftEventStore() {
            private boolean raced;

            @Override
            public AircraftStream append(RegistrationNumber registration, long expectedVersion, List<AircraftEvent> events) {
                if (!raced) {
                    raced = true;
                    eventStore.append(registration, expectedVersion, List.of(new AircraftReserved("f-2",
                            DAY.plusHours(10).plusMinutes(15).toInstant(), DAY.plusHours(11).plusMinutes(15).toInstant())));
                }
                return eventStore.append(registration, expectedVersion, events);
            }

            @Override
            public AircraftStream load(RegistrationNumber registration) {
                return eventStore.load(registration);
            }
        };
        FlightCopyRepository none = mock(FlightCopyRepository.class);
        when(none.findById(any())).thenReturn(Optional.empty());
        RecordFlightCopyUseCase onThisReplica = new RecordFlightCopyUseCase(none, racing);

        assertThrows(AircraftUnavailableForFlightException.class, () -> onThisReplica.execute(flight("f-1", 10, 0)));

        assertEquals(1, events().stream().filter(AircraftReserved.class::isInstance).count());
        assertInstanceOf(AircraftReservationRefused.class, lastEvent());
    }

    @Test
    void ensureAnInvalidStatusIsRejected() {
        assertThrows(DomainException.class, () -> useCase.execute(flight("f-1", 10, 0, "LANDED", 1)));
    }
}
