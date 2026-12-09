package aisafe.slots.domain;

import aisafe.airports.domain.IataCode;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * A departure slot held by one flight operation (step T2 of the "Schedule Flight Operation" Saga).
 *
 * <p>Slots are counted per airport and per hour (UTC): an airport with N slots per hour has slots
 * number 1 to N in each hour, and each slot belongs to at most one flight operation. The flight
 * operation identifies the reservation, so asking twice for the same flight operation finds the
 * same slot (idempotency).</p>
 */
public class SlotReservation {

    private final String flightOperationId;
    private final IataCode airport;
    private final Instant hour;
    private final int slotNumber;

    public SlotReservation(String flightOperationId, IataCode airport, Instant hour, int slotNumber) {
        if (flightOperationId == null || flightOperationId.isBlank()) {
            throw new InvalidSlotReservationException("The flight operation is required.");
        }
        if (airport == null) {
            throw new InvalidSlotReservationException("The airport is required.");
        }
        if (hour == null || !hour.equals(hour.truncatedTo(ChronoUnit.HOURS))) {
            throw new InvalidSlotReservationException("The slot hour must be a whole hour (UTC).");
        }
        if (slotNumber < 1) {
            throw new InvalidSlotReservationException("Slot numbers start at 1.");
        }
        this.flightOperationId = flightOperationId;
        this.airport = airport;
        this.hour = hour;
        this.slotNumber = slotNumber;
    }

    /** The hour (UTC) whose slots a departure at this instant uses. */
    public static Instant hourOf(Instant departure) {
        return departure.truncatedTo(ChronoUnit.HOURS);
    }

    public String getFlightOperationId() { return flightOperationId; }
    public IataCode getAirport() { return airport; }
    public Instant getHour() { return hour; }
    public int getSlotNumber() { return slotNumber; }
}
