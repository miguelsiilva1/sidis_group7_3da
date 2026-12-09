package aisafe.slots.infrastructure.persistence.jpa;

import aisafe.airports.domain.IataCode;
import aisafe.slots.domain.SlotReservation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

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
 * many requests arrive at the same time. Runs without the test transaction: saveIfFree commits on its own.
 */
@DataJpaTest
@ActiveProfiles("jpa")
@Import({SlotReservationJpaRepository.class, JpaSlotCapacities.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SlotReservationJpaRepositoryTest {

    private static final IataCode MAD = new IataCode("MAD");
    private static final Instant TEN = Instant.parse("2026-12-29T10:00:00Z");

    @Autowired
    private SlotReservationJpaRepository repository;

    @Autowired
    private JpaSlotCapacities capacities;

    @Autowired
    private SpringDataDepartureSlotRepository rows;

    @BeforeEach
    void empty() {
        rows.deleteAll();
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
        assertEquals(capacity, rows.count());
    }
}
