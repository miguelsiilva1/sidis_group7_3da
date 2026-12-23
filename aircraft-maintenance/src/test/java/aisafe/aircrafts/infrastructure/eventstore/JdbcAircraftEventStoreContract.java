package aisafe.aircrafts.infrastructure.eventstore;

import aisafe.aircrafts.domain.AircraftEvent;
import aisafe.aircrafts.domain.AircraftEvent.AircraftDetailsChanged;
import aisafe.aircrafts.domain.AircraftEvent.AircraftRegistered;
import aisafe.aircrafts.domain.AircraftEvent.AircraftStatusChanged;
import aisafe.aircrafts.domain.AircraftState;
import aisafe.aircrafts.domain.AircraftStatus;
import aisafe.aircrafts.domain.AircraftStream;
import aisafe.aircrafts.domain.RecordedAircraftEvent;
import aisafe.aircrafts.domain.RegistrationNumber;
import aisafe.shared.domain.ConcurrencyException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The aircraft event store on H2 in PostgreSQL mode (the local default) and on a real PostgreSQL
 * (what the cluster runs): the same rules on both.
 */
abstract class JdbcAircraftEventStoreContract {

    private static final AircraftRegistered REGISTERED = new AircraftRegistered("Airbus A320neo",
            LocalDate.of(2020, 1, 1), AircraftStatus.AVAILABLE, 150, 5000.0, List.of("WiFi"));

    private final List<AircraftStreamChanged> published = new ArrayList<>();

    abstract EventStoreDatabase database();

    private JdbcAircraftEventStore store() {
        return new JdbcAircraftEventStore(database(), new AircraftEventCodec(JsonMapper.builder().build()),
                new EventCauses(), event -> published.add((AircraftStreamChanged) event));
    }

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
        MDC.clear();
    }

    private static AircraftEvent seats(int seats) {
        return new AircraftDetailsChanged("Airbus A320neo", LocalDate.of(2020, 1, 1), seats, 5000.0, List.of("WiFi"));
    }

    @Test
    void ensureAppendedEventsAreTheStream() {
        RegistrationNumber registration = new RegistrationNumber("CS-ESA");
        AircraftStream after = store().append(registration, 0, List.of(REGISTERED, new AircraftStatusChanged(AircraftStatus.INACTIVE)));

        AircraftStream loaded = store().load(registration);
        assertEquals(after, loaded);
        assertEquals(2, loaded.version());
        assertEquals(AircraftStatus.INACTIVE, loaded.state().status());
        assertEquals(List.of(new AircraftStreamChanged(after)), published);
    }

    @Test
    void ensureAnUnknownAircraftHasAnEmptyStream() {
        AircraftStream stream = store().load(new RegistrationNumber("CS-ESZ"));

        assertEquals(0, stream.version());
        assertFalse(stream.exists());
    }

    @Test
    void ensureAnAppendExpectingAnOldVersionIsRefused() {
        RegistrationNumber registration = new RegistrationNumber("CS-ESB");
        store().append(registration, 0, List.of(REGISTERED));

        assertThrows(ConcurrencyException.class, () -> store().append(registration, 0, List.of(REGISTERED)));
        assertThrows(ConcurrencyException.class, () -> store().append(registration, 2, List.of(seats(140))));
        assertEquals(1, store().load(registration).version());
    }

    /** Two replicas that read the same version and append at once: one wins, the other is told. */
    @Test
    void ensureOnlyOneOfTwoConcurrentAppendsWins() throws Exception {
        RegistrationNumber registration = new RegistrationNumber("CS-ESC");
        store().append(registration, 0, List.of(REGISTERED));
        CountDownLatch start = new CountDownLatch(1);
        Callable<Boolean> append = () -> {
            start.await();
            try {
                store().append(registration, 1, List.of(seats(140)));
                return true;
            } catch (ConcurrencyException e) {
                return false;
            }
        };
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<Boolean> first = pool.submit(append);
            Future<Boolean> second = pool.submit(append);
            start.countDown();
            assertNotEquals(first.get(), second.get());
        }
        assertEquals(2, store().load(registration).version());
    }

    @Test
    void ensureASnapshotIsStoredEveryFiveEventsAndLoadingStartsFromIt() {
        RegistrationNumber registration = new RegistrationNumber("CS-ESD");
        store().append(registration, 0, List.of(REGISTERED, seats(141), seats(142), seats(143), seats(144), seats(145), seats(146)));

        List<Long> snapshots = database().jdbc()
                .sql("SELECT version FROM aircraft_snapshot WHERE stream_id = 'CS-ESD' ORDER BY version")
                .query(Long.class).list();
        assertEquals(List.of(5L), snapshots);

        // Events 1 to 5 are not read again: spoil one, the snapshot still gives the state
        database().jdbc().sql("UPDATE aircraft_event SET payload = 'not json' WHERE stream_id = 'CS-ESD' AND version = 3").update();
        AircraftStream loaded = store().load(registration);
        assertEquals(7, loaded.version());
        assertEquals(146, loaded.state().seatCapacity());
    }

    @Test
    void ensureTheSnapshotHoldsTheSameStateAsTheReplay() {
        RegistrationNumber registration = new RegistrationNumber("CS-ESE");
        store().append(registration, 0, List.of(REGISTERED, seats(141), seats(142), seats(143)));
        AircraftState replayed = store().load(registration).state();
        store().append(registration, 4, List.of(new AircraftStatusChanged(AircraftStatus.INACTIVE)));

        String snapshot = database().jdbc()
                .sql("SELECT state FROM aircraft_snapshot WHERE stream_id = 'CS-ESE' AND version = 5").query(String.class).single();
        AircraftState expected = AircraftState.apply(replayed, "CS-ESE", new AircraftStatusChanged(AircraftStatus.INACTIVE));
        assertEquals(expected, new AircraftEventCodec(JsonMapper.builder().build()).readState(snapshot));
    }

    @Test
    void ensureThePastStateIsTheOneAtThatInstant() throws InterruptedException {
        RegistrationNumber registration = new RegistrationNumber("CS-ESF");
        Instant before = Instant.now();
        Thread.sleep(5);
        store().append(registration, 0, List.of(REGISTERED));
        Thread.sleep(5);
        Instant registered = Instant.now();
        Thread.sleep(5);
        store().append(registration, 1, List.of(new AircraftStatusChanged(AircraftStatus.INACTIVE)));

        assertFalse(store().loadAt(registration, before).exists());
        AircraftStream then = store().loadAt(registration, registered);
        assertEquals(1, then.version());
        assertEquals(AircraftStatus.AVAILABLE, then.state().status());
        assertEquals(AircraftStatus.INACTIVE, store().loadAt(registration, Instant.now()).state().status());
    }

    /** The read models order an aircraft's changes by this time: never twice the same millisecond. */
    @Test
    void ensureTheEventsOfAStreamHaveIncreasingTimes() {
        RegistrationNumber registration = new RegistrationNumber("CS-ESH");
        store().append(registration, 0, List.of(REGISTERED, seats(141), seats(142)));
        store().append(registration, 3, List.of(seats(143)));

        List<Long> stamps = List.of(1L, 2L, 3L, 4L).stream().map(v -> store().stampOf(registration, v)).toList();
        assertEquals(stamps.stream().sorted().distinct().toList(), stamps);
    }

    @Test
    void ensureEachEventRecordsWhoCausedIt() {
        RegistrationNumber registration = new RegistrationNumber("CS-ESG");
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("ana", null, "ROLE_ATCC"));
        MDC.put("correlationId", "req-1");
        store().append(registration, 0, List.of(REGISTERED));
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("service:flight-ops", null, "ROLE_SERVICE"));
        store().append(registration, 1, List.of(new AircraftStatusChanged(AircraftStatus.IN_FLIGHT)));
        SecurityContextHolder.clearContext();
        MDC.clear();
        store().append(registration, 2, List.of(new AircraftStatusChanged(AircraftStatus.AVAILABLE)));

        List<RecordedAircraftEvent> history = store().history(registration);
        assertEquals(List.of("ana", "service:flight-ops", "system"), history.stream().map(RecordedAircraftEvent::principal).toList());
        assertEquals(java.util.Arrays.asList(null, "flight-ops", null), history.stream().map(RecordedAircraftEvent::via).toList());
        assertEquals("req-1", history.getFirst().correlationId());
        assertEquals(List.of(1L, 2L, 3L), history.stream().map(RecordedAircraftEvent::version).toList());
        assertEquals(1, history.getFirst().schemaVersion());
    }
}
