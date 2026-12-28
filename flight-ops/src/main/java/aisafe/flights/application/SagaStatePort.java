package aisafe.flights.application;

import aisafe.flights.application.SlotReservationPort.SlotReservationResult;
import aisafe.flights.domain.SagaStep;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;

/**
 * Port for persisting the state of each SFO Saga instance so a restarting replica can resume or
 * compensate an interrupted Saga, and for checking overlapping in-progress Sagas on the same
 * aircraft (isolation countermeasure).
 */
public interface SagaStatePort {

    boolean hasOverlappingInProgressSaga(String aircraftRegistration, OffsetDateTime departure, OffsetDateTime arrival);

    void startSaga(String sagaId, String flightId, String aircraftRegistration, String aircraftModel,
                   String origin, String destination, OffsetDateTime departure, OffsetDateTime arrival);

    /** Records intent to call T2 before sending the command, so a lost reply or crash still triggers release. */
    void markSlotPending(String sagaId);

    void markSlotReserved(String sagaId, SlotReservationResult slot);

    void markSlotRejected(String sagaId, String reason);

    /** Records that the T2 departure slot reservation has been released during compensation. */
    default void markSlotReleased(String sagaId) {
    }

    /** Records intent to call T3 before sending the command, so a lost reply or crash still triggers cancellation. */
    void markAircraftPending(String sagaId);

    void markAircraftReserved(String sagaId);

    void markAircraftRejected(String sagaId, String reason);

    /** Records that the T3 aircraft reservation has been canceled during compensation. */
    default void markAircraftReleased(String sagaId) {
    }

    void markCompleted(String sagaId);

    void markCompensating(String sagaId, SagaStep step, String reason);

    void markCompensated(String sagaId, String reason);

    /** Returns the recorded failure/compensation reason for a flight's latest Saga, if any. */
    default Optional<String> findLastErrorByFlightId(String flightId) {
        return Optional.empty();
    }

    /** Batched lookup of the latest failure/compensation reason per flight id. */
    default Map<String, String> findLastErrorsByFlightIds(Collection<String> flightIds) {
        return Map.of();
    }
}
