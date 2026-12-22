package aisafe.flights.application;

import aisafe.flights.application.SlotReservationPort.SlotReservationResult;
import aisafe.flights.domain.SagaStep;

import java.time.OffsetDateTime;

/**
 * Port for persisting the state of each SFO Saga instance so a restarting replica can resume or
 * compensate an interrupted Saga, and for checking overlapping in-progress Sagas on the same
 * aircraft (isolation countermeasure).
 */
public interface SagaStatePort {

    boolean hasOverlappingInProgressSaga(String aircraftRegistration, OffsetDateTime departure, OffsetDateTime arrival);

    void startSaga(String sagaId, String flightId, String aircraftRegistration, String aircraftModel,
                   String origin, String destination, OffsetDateTime departure, OffsetDateTime arrival);

    void markSlotReserved(String sagaId, SlotReservationResult slot);

    void markAircraftReserved(String sagaId);

    void markCompleted(String sagaId);

    void markCompensating(String sagaId, SagaStep step, String reason);

    void markCompensated(String sagaId, String reason);
}
