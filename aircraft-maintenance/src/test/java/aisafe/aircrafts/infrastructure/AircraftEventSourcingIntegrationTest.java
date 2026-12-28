package aisafe.aircrafts.infrastructure;

import aisafe.aircrafts.application.RegisterAircraftUseCase;
import aisafe.aircrafts.application.UpdateAircraftUseCase;
import aisafe.aircrafts.application.dtos.RegisterAircraftRequest;
import aisafe.aircrafts.application.dtos.UpdateAircraftRequest;
import aisafe.aircrafts.domain.Aircraft;
import aisafe.aircrafts.domain.AircraftRepository;
import aisafe.aircrafts.domain.AircraftStatus;
import aisafe.aircrafts.domain.RegistrationNumber;
import aisafe.aircrafts.infrastructure.eventstore.AircraftTableProjection;
import aisafe.aircrafts.infrastructure.readmodel.AircraftProjection;
import aisafe.shared.infrastructure.readmodel.ReadModelStore;
import aisafe.aircrafts.infrastructure.eventstore.EventStoreDatabase;
import aisafe.shared.domain.ConcurrencyException;
import aisafe.aircrafts.domain.AircraftEvent;
import aisafe.aircrafts.domain.AircraftEventStore;
import aisafe.aircrafts.domain.RecordedAircraftEvent;
import aisafe.flightcopies.application.RecordFlightCopyUseCase;
import aisafe.flightcopies.application.dtos.RecordFlightCopyRequest;
import aisafe.flightcopies.domain.AircraftUnavailableForFlightException;
import aisafe.flightcopies.domain.FlightCopyRepository;
import aisafe.maintenance.application.CreateMaintenanceRecordUseCase;
import aisafe.maintenance.application.UpdateMaintenanceRecordUseCase;
import aisafe.maintenance.application.dtos.CreateMaintenanceRecordRequest;
import aisafe.maintenance.application.dtos.UpdateMaintenanceRecordsRequest;
import aisafe.maintenance.domain.MaintenanceComponent;
import aisafe.maintenance.domain.MaintenanceRecordRepository;
import aisafe.maintenance.domain.MaintenanceStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The aircraft through its event stream, in the running service: written by the use cases,
 * projected into this replica's table, queried in the past, rebuilt. The roles are checked
 * separately (AircraftEventSourcingSecurityTest).
 */
@SpringBootTest(properties = "aisafe.event-store.projection-delay-ms=3600000")
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("jpa")
class AircraftEventSourcingIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private RegisterAircraftUseCase register;
    @Autowired private UpdateAircraftUseCase update;
    @Autowired private AircraftRepository aircraftRepository;
    @Autowired private AircraftTableProjection projection;
    @Autowired private EventStoreDatabase eventStore;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private ReadModelStore readModel;
    @Autowired private RecordFlightCopyUseCase recordFlightCopy;
    @Autowired private FlightCopyRepository flightCopies;
    @Autowired private AircraftEventStore aircraftEvents;
    @Autowired private CreateMaintenanceRecordUseCase createMaintenance;
    @Autowired private UpdateMaintenanceRecordUseCase updateMaintenance;
    @Autowired private MaintenanceRecordRepository maintenanceRecords;

    @BeforeEach
    void signIn() {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("ana", null, "ROLE_ATCC"));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    /** The flight copies stored here leave the table as the other tests expect it (empty). */
    @AfterEach
    void forgetFlightCopies() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> List.of(
                "race-0", "race-1", "race-2", "race-3", "race-4", "race-5", "m-1", "m-2").forEach(id ->
                flightCopies.findById(id).ifPresent(flightCopies::delete)));
    }

    /** The table read as the use cases read it: in a transaction (the model is loaded lazily). */
    private Optional<Aircraft> projected(String registration) {
        return new TransactionTemplate(transactions).execute(status ->
                aircraftRepository.findByRegistrationNumber(new RegistrationNumber(registration)));
    }

    private void registerAircraft(String registration) {
        register.execute(new RegisterAircraftRequest(registration, "Airbus A320neo", LocalDate.of(2020, 1, 1), 150,
                5000.0, "AVAILABLE", List.of()));
    }

    private UpdateAircraftRequest withStatus(String status) {
        return new UpdateAircraftRequest(null, null, null, null, null, status);
    }

    @Test
    void ensureTheTableIsAProjectionWithTheStreamVersion() {
        registerAircraft("CS-EIA");
        update.execute(new RegistrationNumber("CS-EIA"), withStatus("INACTIVE"), 1L);

        RegistrationNumber registration = new RegistrationNumber("CS-EIA");
        assertEquals(AircraftStatus.INACTIVE, projected(registration.getNumber()).orElseThrow().getStatus());
        assertEquals(2L, aircraftRepository.findVersionFor(registration));
    }

    @Test
    void ensureAStaleVersionIsRefused() {
        registerAircraft("CS-EIB");
        update.execute(new RegistrationNumber("CS-EIB"), withStatus("INACTIVE"), 1L);

        assertThrows(ConcurrencyException.class,
                () -> update.execute(new RegistrationNumber("CS-EIB"), withStatus("AVAILABLE"), 1L));
    }

    @Test
    void ensureThePastStateAndTheHistoryAreAnswered() throws Exception {
        registerAircraft("CS-EIC");
        Thread.sleep(5);
        Instant registered = Instant.now();
        Thread.sleep(5);
        update.execute(new RegistrationNumber("CS-EIC"), withStatus("UNDER_MAINTENANCE"), 1L);

        mockMvc.perform(get("/api/v3/aircraft/CS-EIC/state").param("at", registered.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.status").value("AVAILABLE"));
        mockMvc.perform(get("/api/v3/aircraft/CS-EIC/state"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.status").value("UNDER_MAINTENANCE"));
        mockMvc.perform(get("/api/v3/aircraft/CS-EIC/state").param("at", "2000-01-01T00:00:00Z"))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v3/aircraft/CS-EIC/events"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].type").value("AircraftRegistered"))
                .andExpect(jsonPath("$[0].schemaVersion").value(1))
                .andExpect(jsonPath("$[0].principal").value("ana"))
                .andExpect(jsonPath("$[1].type").value("AircraftStatusChanged"))
                .andExpect(jsonPath("$[1].data.status").value("UNDER_MAINTENANCE"));
    }

    /** An event another replica appended reaches this replica's table and read model at the next catch-up, with no message. */
    @Test
    void ensureEventsOfAnotherReplicaAreProjected() {
        eventStore.jdbc().sql("""
                        INSERT INTO aircraft_event (event_id, stream_id, version, type, schema_version, payload, principal, occurred_at)
                        VALUES (?, 'CS-EID', 1, 'AircraftRegistered', 1, ?, 'bruno', CURRENT_TIMESTAMP)""")
                .params(UUID.randomUUID(), "{\"modelName\":\"Airbus A320neo\",\"manufacturingDate\":\"2021-02-03\","
                        + "\"status\":\"AVAILABLE\",\"seatCapacity\":140,\"range\":4000.0,\"features\":[]}")
                .update();
        assertTrue(projected("CS-EID").isEmpty());

        projection.catchUp();

        assertEquals(140, projected("CS-EID").orElseThrow().getSeatCapacity());
        ReadModelStore.Row row = readModel.find(AircraftProjection.ENTITY, "CS-EID").orElseThrow();
        assertEquals(140, row.view().get("seatCapacity").asInt());
        assertEquals(1L, row.version());
    }

    @Test
    void ensureTheProjectionCanBeRebuiltFromScratch() throws Exception {
        registerAircraft("CS-EIE");
        update.execute(new RegistrationNumber("CS-EIE"), withStatus("INACTIVE"), 1L);
        // Damage the projection: the rebuild must not depend on it
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                aircraftRepository.findByRegistrationNumber(new RegistrationNumber("CS-EIE")).ifPresent(aircraftRepository::delete));

        mockMvc.perform(post("/api/v3/aircraft/projections/rebuild")).andExpect(status().isOk());

        RegistrationNumber registration = new RegistrationNumber("CS-EIE");
        assertEquals(AircraftStatus.INACTIVE, projected(registration.getNumber()).orElseThrow().getStatus());
        assertEquals(2L, aircraftRepository.findVersionFor(registration));
        assertTrue(aircraftRepository.existsByRegistrationNumber(new RegistrationNumber("CS-TKA")), "the sample data is replayed too");
    }

    private static final OffsetDateTime DAY = OffsetDateTime.of(2027, 3, 15, 0, 0, 0, 0, ZoneOffset.UTC);

    private static RecordFlightCopyRequest flight(String id, String registration, int hour, int minute) {
        OffsetDateTime departure = DAY.plusHours(hour).plusMinutes(minute);
        return new RecordFlightCopyRequest(id, departure, departure.plusHours(1), "SCHEDULED", "LIS", "OPO", registration, 1L);
    }

    private List<AircraftEvent> eventsOf(String registration) {
        return aircraftEvents.history(new RegistrationNumber(registration)).stream().map(RecordedAircraftEvent::event).toList();
    }

    @Test
    void ensureOverlappingFlightsAskingAtOnceAreNeverBothReserved() throws Exception {
        registerAircraft("CS-EIF");
        int sagas = 6;
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Boolean>> tasks = new ArrayList<>();
        for (int i = 0; i < sagas; i++) {
            RecordFlightCopyRequest request = flight("race-" + i, "CS-EIF", 10, i * 5); // all within 37 min of each other
            tasks.add(() -> {
                SecurityContextHolder.getContext().setAuthentication(
                        new TestingAuthenticationToken("service:flight-ops", null, "ROLE_SERVICE"));
                start.await();
                try {
                    recordFlightCopy.execute(request);
                    return true;
                } catch (AircraftUnavailableForFlightException e) {
                    return false;
                }
            });
        }
        ExecutorService pool = Executors.newFixedThreadPool(sagas);
        try {
            List<Future<Boolean>> results = tasks.stream().map(pool::submit).toList();
            start.countDown();
            long reserved = 0;
            for (Future<Boolean> result : results) {
                reserved += result.get() ? 1 : 0;
            }
            assertEquals(1, reserved);
        } finally {
            pool.shutdownNow();
        }
        List<AircraftEvent> events = eventsOf("CS-EIF");
        assertEquals(1, events.stream().filter(AircraftEvent.AircraftReserved.class::isInstance).count());
        assertEquals(sagas - 1, events.stream().filter(AircraftEvent.AircraftReservationRefused.class::isInstance).count());
    }

    @Test
    void ensurePlannedMaintenanceKeepsFlightsOutOfItsWindowUntilItIsCompleted() {
        registerAircraft("CS-EIG");
        UUID record = createMaintenance.execute(new CreateMaintenanceRecordRequest("Starter motor check",
                LocalDateTime.of(2027, 3, 15, 10, 30), 90, List.of("ST-1001"), null, "Inspection to the starter motor",
                MaintenanceStatus.PLANNED, "CS-EIG", Set.of(MaintenanceComponent.ENGINE), BigDecimal.TEN)).id();

        assertInstanceOf(AircraftEvent.MaintenanceWindowSet.class, eventsOf("CS-EIG").getLast());
        assertThrows(AircraftUnavailableForFlightException.class,
                () -> recordFlightCopy.execute(flight("m-1", "CS-EIG", 11, 0)));

        updateMaintenance.execute(record, new UpdateMaintenanceRecordsRequest(MaintenanceStatus.COMPLETED, null),
                maintenanceRecords.findVersionFor(record));

        assertInstanceOf(AircraftEvent.MaintenanceWindowCleared.class, eventsOf("CS-EIG").getLast());
        recordFlightCopy.execute(flight("m-2", "CS-EIG", 11, 0));
        assertInstanceOf(AircraftEvent.AircraftReserved.class, eventsOf("CS-EIG").getLast());
    }
}
