package aisafe.slots.domain;

import aisafe.shared.domain.BaseRepository;

import java.util.Optional;

/**
 * Departure slots reserved by flight operations.
 *
 * <p>The store guarantees the capacity: a slot number is held by one flight operation at most
 * (unique per airport, hour and number), and a flight operation holds one slot at most.</p>
 */
public interface SlotReservationRepository extends BaseRepository<SlotReservation> {

    Optional<SlotReservation> findByFlightOperationId(String flightOperationId);

    /**
     * Stores the reservation unless its slot number (or its flight operation) is already taken.
     * Runs on its own, so a refusal leaves the caller's work intact.
     *
     * @return true if stored, false if the slot or the flight operation was taken
     */
    boolean saveIfFree(SlotReservation reservation);
}
