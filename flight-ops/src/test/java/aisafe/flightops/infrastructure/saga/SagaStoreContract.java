package aisafe.flightops.infrastructure.saga;

import aisafe.flights.application.SlotReservationPort.SlotReservationResult;
import aisafe.flights.domain.SagaStatus;
import aisafe.flights.domain.SagaStep;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.OptimisticLockingFailureException;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The state of the Sagas in the database shared by the replicas, checked on H2 in PostgreSQL mode
 * (the local default) and on a real PostgreSQL (what the cluster runs).
 */
abstract class SagaStoreContract {

    private static final OffsetDateTime TEN = OffsetDateTime.of(2026, 12, 29, 10, 0, 0, 0, ZoneOffset.UTC);

    private SagaInstanceRepository repository;
    private SagaStateService state;

    abstract SagaDatabase database();

    @BeforeEach
    void start() {
        database().jdbc().sql("DELETE FROM saga_instance").update();
        repository = new SagaInstanceRepository(database());
        state = new SagaStateService(repository);
        state.startSaga("saga-1", "42", "CS-TPA", "A320", "OPO", "LIS", TEN, TEN.plusHours(2));
    }

    @Test
    void ensureEachStepIsStored() {
        state.markSlotReserved("saga-1", new SlotReservationResult("RESERVED", "42", "OPO", TEN.toInstant(), 2, null, null));
        state.markAircraftReserved("saga-1");

        SagaInstance saga = repository.findById("saga-1").orElseThrow();
        assertEquals(SagaStatus.IN_PROGRESS, saga.getStatus());
        assertEquals(SagaStep.T3_AIRCRAFT_RESERVED, saga.getCurrentStep());
        assertTrue(saga.isT2SlotReserved());
        assertEquals(TEN.toInstant(), saga.getT2SlotHour());
        assertEquals(2, saga.getT2SlotNumber());
        assertEquals(TEN.toInstant(), saga.getDepartureDateTime().toInstant());
    }

    @Test
    void ensureASagaInProgressIsSeenByOverlappingOnesUntilItEnds() {
        assertTrue(state.hasOverlappingInProgressSaga("CS-TPA", TEN.plusHours(1), TEN.plusHours(3)));
        assertFalse(state.hasOverlappingInProgressSaga("CS-TPA", TEN.plusHours(2), TEN.plusHours(3)));

        state.markCompleted("saga-1");

        assertFalse(state.hasOverlappingInProgressSaga("CS-TPA", TEN.plusHours(1), TEN.plusHours(3)));
    }

    @Test
    void ensureOnlyOneReplicaRecoversAStaleSaga() {
        OffsetDateTime later = OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(1);
        List<SagaStatus> unfinished = List.of(SagaStatus.IN_PROGRESS, SagaStatus.COMPENSATING);
        SagaInstance one = repository.findByStatusInAndUpdatedAtBefore(unfinished, later).getFirst();
        SagaInstance other = repository.findByStatusInAndUpdatedAtBefore(unfinished, later).getFirst();

        repository.save(one);

        assertThrows(OptimisticLockingFailureException.class, () -> repository.save(other));
    }
}
