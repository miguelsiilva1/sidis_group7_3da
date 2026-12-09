package aisafe.slots.application;

import aisafe.shared.application.UseCase;
import aisafe.slots.application.dtos.SlotResult;
import aisafe.slots.domain.SlotReservationRepository;

/**
 * Compensation of step T2: frees the departure slot of a flight operation. Idempotent: releasing a
 * slot that is not held (released before, or never reserved because T2 was rejected) still answers
 * RELEASED, so the orchestrator can repeat it safely.
 */
@UseCase
public class ReleaseDepartureSlotUseCase {

    private final SlotReservationRepository reservations;

    public ReleaseDepartureSlotUseCase(SlotReservationRepository reservations) {
        this.reservations = reservations;
    }

    public SlotResult execute(String flightOperationId) {
        reservations.findByFlightOperationId(flightOperationId).ifPresent(reservations::delete);
        return SlotResult.released(flightOperationId);
    }
}
