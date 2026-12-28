package aisafe.aircraftmaintenance.infrastructure;

import aisafe.aircrafts.application.AircraftAcrossReplicas;
import aisafe.aircrafts.domain.*;
import aisafe.flightcopies.domain.FlightCopy;
import aisafe.flightcopies.domain.FlightCopyRepository;
import aisafe.flightcopies.domain.FlightCopyStatus;
import aisafe.aircrafts.domain.AircraftEvent.AircraftRegistered;
import aisafe.aircrafts.infrastructure.replication.AircraftReplicaHandler;
import aisafe.flightcopies.infrastructure.replication.FlightCopyReplica;
import aisafe.flightcopies.infrastructure.replication.FlightCopyReplicaHandler;
import aisafe.shared.infrastructure.replication.OutboxEntry;
import aisafe.shared.infrastructure.replication.OutboxRepository;
import aisafe.shared.infrastructure.replication.ReplicaApplier;
import aisafe.shared.infrastructure.replication.ReplicaEnvelope;
import aisafe.shared.infrastructure.replication.ReplicaExporter;
import aisafe.shared.infrastructure.replication.Replicator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * This replica is aircraft-maintenance-0 in a ring of three (the peers do not exist: nothing is
 * delivered, the test only looks at what is written to the outbox). The flight copies are the
 * records replicated here; the aircraft are not (since Assignment 3 every replica projects them
 * from the shared event store).
 */
@SpringBootTest(properties = {
        "aisafe.node.id=aircraft-maintenance-0",
        "aisafe.peers=http://aircraft-maintenance-0.test.invalid:1,http://aircraft-maintenance-1.test.invalid:1,http://aircraft-maintenance-2.test.invalid:1",
        "aisafe.replication.dispatch-interval-ms=3600000"
})
@ActiveProfiles("jpa")
@Transactional
class ReplicationIntegrationTest {

    @Autowired private OutboxRepository outbox;
    @Autowired private AircraftModelRepository modelRepository;
    @Autowired private AircraftRepository aircraftRepository;
    @Autowired private ReplicaApplier applier;
    @Autowired private FlightCopyReplicaHandler flightCopyHandler;
    @Autowired private AircraftEventStore aircraftEvents;
    @Autowired private Replicator replicator;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ReplicaExporter exporter;
    @Autowired private FlightCopyRepository flightCopyRepository;
    @Autowired private AircraftAcrossReplicas aircraftAcrossReplicas;

    @BeforeEach
    void setUp() {
        outbox.deleteAll();
    }

    private ReplicaEnvelope fromPeer(String key, long version, Object payload, long stamp) {
        return new ReplicaEnvelope(key, "aircraft-maintenance-2", version, objectMapper.valueToTree(payload), stamp,
                "aircraft-maintenance-2", false);
    }

    private List<String> targetsOf(String pathPrefix) {
        return outbox.findAll().stream()
                .filter(e -> e.getPath().startsWith(pathPrefix))
                .map(OutboxEntry::getTargetNode)
                .sorted()
                .toList();
    }

    @Test
    void ensureNewModelIsSentToEveryOtherReplica() {
        modelRepository.save(new AircraftModel("Test Model X", Manufacturer.AIRBUS, 1000.0, 3000.0, 700.0, null, 100));

        assertEquals(List.of("aircraft-maintenance-1", "aircraft-maintenance-2"),
                targetsOf("/internal/replicas/aircraft-models"));
    }

    private static FlightCopy copy(String id, FlightCopyStatus status, long version) {
        OffsetDateTime departure = OffsetDateTime.of(2025, 3, 1, 8, 0, 0, 0, ZoneOffset.UTC);
        return new FlightCopy(id, departure, departure.plusHours(2), status, "OPO", "LIS",
                new RegistrationNumber("CS-TKA"), version);
    }

    private void register(String registration) {
        RegistrationNumber number = new RegistrationNumber(registration);
        aircraftEvents.append(number, aircraftEvents.load(number).version(), List.of(new AircraftRegistered(
                "Airbus A320neo", LocalDate.of(2022, 1, 1), AircraftStatus.AVAILABLE, 150, 5000.0, List.of())));
    }

    @Test
    void ensureNewFlightCopyIsSentToTheSuccessorOnly() {
        flightCopyRepository.save(copy("F-REP", FlightCopyStatus.SCHEDULED, 1));

        assertEquals(List.of("aircraft-maintenance-1"), targetsOf("/internal/replicas/flight-copies"));
        assertEquals("aircraft-maintenance-0", replicator.homeOf(FlightCopyReplicaHandler.TYPE, "F-REP").orElseThrow());
    }

    @Test
    void ensureAircraftAreProjectedHereAndNotReplicated() {
        register("CS-REP");

        assertTrue(aircraftRepository.existsByRegistrationNumber(new RegistrationNumber("CS-REP")));
        assertEquals(1L, aircraftRepository.findVersionFor(new RegistrationNumber("CS-REP")));
        assertTrue(targetsOf("/internal/replicas/" + AircraftReplicaHandler.TYPE).isEmpty());
    }

    @Test
    void ensureReceivedReplicaIsStoredWithTheSendersVersionAndNotSentAgain() {
        applier.apply(flightCopyHandler, fromPeer("F-RCV", 4L, FlightCopyReplica.from(copy("F-RCV", FlightCopyStatus.SCHEDULED, 4)), 1_000));

        assertEquals(4L, flightCopyRepository.findById("F-RCV").orElseThrow().getVersion());
        assertEquals("aircraft-maintenance-2", replicator.homeOf(FlightCopyReplicaHandler.TYPE, "F-RCV").orElseThrow());
        assertTrue(outbox.findAll().isEmpty(), "a received replica is not sent on");
    }

    @Test
    void ensureOlderChangeIsIgnored() {
        applier.apply(flightCopyHandler, fromPeer("F-OLD", 5L, FlightCopyReplica.from(copy("F-OLD", FlightCopyStatus.SCHEDULED, 5)), 2_000));
        applier.apply(flightCopyHandler, fromPeer("F-OLD", 3L, FlightCopyReplica.from(copy("F-OLD", FlightCopyStatus.CANCELED, 3)), 1_000));

        assertEquals(FlightCopyStatus.SCHEDULED, flightCopyRepository.findById("F-OLD").orElseThrow().getStatus());
    }

    @Test
    void ensureChangeOnTheSuccessorGoesBackToTheHome() {
        applier.apply(flightCopyHandler, fromPeer("F-UPD", 1L, FlightCopyReplica.from(copy("F-UPD", FlightCopyStatus.SCHEDULED, 1)), 1_000));

        flightCopyRepository.save(copy("F-UPD", FlightCopyStatus.DELAYED, 2));

        assertEquals(List.of("aircraft-maintenance-2"), targetsOf("/internal/replicas/flight-copies"));
    }

    @Test
    void ensureGatheredAircraftIncludeThoseHeldHereWhenPeersDoNotAnswer() {
        register("CS-GAT");

        List<Aircraft> all = aircraftAcrossReplicas.findAll();

        assertTrue(all.stream().anyMatch(a -> a.getRegistrationNumber().getNumber().equals("CS-GAT")
                && a.getModel().getModelName().equals("Airbus A320neo")));
        List<String> registrations = all.stream().map(a -> a.getRegistrationNumber().getNumber()).toList();
        assertEquals(registrations.stream().sorted().toList(), registrations);
    }

    @Test
    void ensureDeletionLeavesATombstoneThatStopsAStaleCopyFromBringingItBack() {
        FlightCopyReplica replica = FlightCopyReplica.from(copy("F-DEL", FlightCopyStatus.SCHEDULED, 1));
        applier.apply(flightCopyHandler, fromPeer("F-DEL", 1L, replica, 1_000));

        flightCopyRepository.delete(flightCopyRepository.findById("F-DEL").orElseThrow());
        boolean revived = applier.apply(flightCopyHandler, fromPeer("F-DEL", 1L, replica, 1_000));

        assertFalse(revived);
        assertTrue(flightCopyRepository.findById("F-DEL").isEmpty());
        List<ReplicaEnvelope> exported = exporter.export(flightCopyHandler, "aircraft-maintenance-2");
        assertTrue(exported.stream().anyMatch(e -> e.key().equals("F-DEL") && e.deleted()),
                "the tombstone is exported to the other holder");
        assertEquals(List.of("aircraft-maintenance-2"), targetsOf("/internal/replicas/flight-copies"),
                "this replica holds the copy: the deletion goes to the record's home");
    }
}
