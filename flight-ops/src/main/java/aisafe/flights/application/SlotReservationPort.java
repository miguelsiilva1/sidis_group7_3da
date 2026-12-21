package aisafe.flights.application;

import java.time.Instant;

/**
 * Port for step T2 of the SFO Saga: reserving and releasing a departure slot in airports-routes.
 */
public interface SlotReservationPort {

    SlotReservationResult reserveSlot(String flightOperationId, String origin, String destination,
                                      String aircraftModel, Instant departure);

    void releaseSlot(String flightOperationId);

    /**
     * Outcome of a T2 slot reservation call, mirroring airports-routes' {@code SlotResult}.
     */
    record SlotReservationResult(String outcome, String flightOperationId, String airport,
                                 Instant hour, Integer slotNumber, String reason, String detail) {
        public boolean isReserved() {
            return "RESERVED".equalsIgnoreCase(outcome);
        }
    }
}
