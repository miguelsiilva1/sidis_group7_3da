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

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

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

    @BeforeEach
    void signIn() {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("ana", null, "ROLE_ATCC"));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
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
}
