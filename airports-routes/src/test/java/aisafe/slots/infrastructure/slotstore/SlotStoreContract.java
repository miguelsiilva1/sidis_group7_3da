package aisafe.slots.infrastructure.slotstore;

import aisafe.airports.domain.IataCode;
import aisafe.slots.domain.SlotReservation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The capacity of an hour is kept by the database (unique airport, hour and slot number), also when
 * many requests arrive at the same time. Checked on H2 in PostgreSQL mode (the local default) and on
 * a real PostgreSQL (what the cluster runs).
 */
abstract class SlotStoreContract {

    private static final IataCode MAD = new IataCode("MAD");
    private static final Instant TEN = Instant.parse("2026-12-29T10:00:00Z");

    private SlotReservationJdbcRepository repository;
    private JdbcSlotCapacities capacities;

    abstract SlotDatabase database();

    @BeforeEach
    void empty() {
        repository = new SlotReservationJdbcRepository(database());
        capacities = new JdbcSlotCapacities(database(), 2);
        repository.findAll().forEach(repository::delete);
        database().jdbc().sql("DELETE FROM released_flight_operation").update();
    }

    @Test
    void ensureASlotNumberIsHeldByOneFlightOperationOnly() {
        assertTrue(repository.saveIfFree(new SlotReservation("FO-1", MAD, TEN, 1)));
        assertFalse(repository.saveIfFree(new SlotReservation("FO-2", MAD, TEN, 1)));
        assertTrue(repository.saveIfFree(new SlotReservation("FO-2", MAD, TEN, 2)));
    }

    @Test
    void ensureAFlightOperationHoldsOneSlotOnly() {
        assertTrue(repository.saveIfFree(new SlotReservation("FO-1", MAD, TEN, 1)));
        assertFalse(repository.saveIfFree(new SlotReservation("FO-1", MAD, TEN, 2)));
        assertEquals(1, repository.findByFlightOperationId("FO-1").orElseThrow().getSlotNumber());
    }

    @Test
    void ensureReleasedSlotCanBeTakenAgain() {
        repository.saveIfFree(new SlotReservation("FO-1", MAD, TEN, 1));
        repository.delete(repository.findByFlightOperationId("FO-1").orElseThrow());

        assertTrue(repository.saveIfFree(new SlotReservation("FO-2", MAD, TEN, 1)));
    }

    @Test
    void ensureAReleasedFlightOperationTakesNoSlotAgain() {
        repository.saveIfFree(new SlotReservation("FO-1", MAD, TEN, 1));
        repository.release("FO-1");
        repository.release("FO-1");

        assertTrue(repository.isReleased("FO-1"));
        assertFalse(repository.saveIfFree(new SlotReservation("FO-1", MAD, TEN, 1)));
        assertEquals(0, repository.count());
        assertTrue(repository.saveIfFree(new SlotReservation("FO-2", MAD, TEN, 1)));
    }

    @Test
    @Timeout(60)
    void ensureAReservationAndItsReleaseAtTheSameMomentNeverLeaveTheSlotHeld() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        for (int i = 0; i < 50; i++) {
            String id = "FO-race-" + i;
            List<Callable<Boolean>> both = List.of(
                    () -> repository.saveIfFree(new SlotReservation(id, MAD, TEN, 1)),
                    () -> { repository.release(id); return true; });
            for (Future<Boolean> done : pool.invokeAll(both)) {
                done.get();
            }
            assertTrue(repository.findByFlightOperationId(id).isEmpty(), id + " still holds a slot");
        }
        pool.shutdown();
    }

    @Test
    void ensureCapacityComesFromSeedOrDefault() {
        assertEquals(4, capacities.perHour(new IataCode("LIS")));
        assertEquals(3, capacities.perHour(new IataCode("OPO")));
        assertEquals(2, capacities.perHour(MAD));
    }

    @Test
    @Timeout(60)
    void ensureConcurrentRequestsNeverExceedTheCapacityOfAnHour() throws Exception {
        int capacity = 3;
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Callable<Boolean>> requests = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            String id = "FO-" + i;
            requests.add(() -> {
                for (int number = 1; number <= capacity; number++) {
                    if (repository.saveIfFree(new SlotReservation(id, MAD, TEN, number))) {
                        return true;
                    }
                }
                return false;
            });
        }
        long reserved = 0;
        for (Future<Boolean> result : pool.invokeAll(requests)) {
            if (result.get()) reserved++;
        }
        pool.shutdown();

        assertEquals(capacity, reserved);
        assertEquals(capacity, repository.count());
    }
}
