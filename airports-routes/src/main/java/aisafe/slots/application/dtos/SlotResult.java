package aisafe.slots.application.dtos;

import aisafe.slots.domain.SlotReservation;

import java.time.Instant;

/**
 * The answer to step T2 or to its compensation: what the orchestrator needs to go on or to undo.
 *
 * @param outcome    RESERVED, REJECTED or RELEASED
 * @param reason     why it was rejected (null otherwise)
 * @param detail     a sentence for people (logs, Postman)
 */
public record SlotResult(Outcome outcome, String flightOperationId, String airport, Instant hour,
                         Integer slotNumber, Reason reason, String detail) {

    public enum Outcome { RESERVED, REJECTED, RELEASED }

    public enum Reason { ROUTE_NOT_FOUND, ROUTE_NOT_ACTIVE, AIRPORT_NOT_CERTIFIED, NO_SLOT_AVAILABLE, ALREADY_RELEASED }

    public static SlotResult reserved(SlotReservation r) {
        return new SlotResult(Outcome.RESERVED, r.getFlightOperationId(), r.getAirport().getCode(), r.getHour(),
                r.getSlotNumber(), null, "Slot " + r.getSlotNumber() + " at " + r.getAirport().getCode() + ", " + r.getHour());
    }

    public static SlotResult rejected(String flightOperationId, Reason reason, String detail) {
        return new SlotResult(Outcome.REJECTED, flightOperationId, null, null, null, reason, detail);
    }

    public static SlotResult released(String flightOperationId) {
        return new SlotResult(Outcome.RELEASED, flightOperationId, null, null, null, null, "No slot held");
    }
}
