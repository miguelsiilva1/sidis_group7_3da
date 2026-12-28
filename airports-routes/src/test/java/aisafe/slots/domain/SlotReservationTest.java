package aisafe.slots.domain;

import aisafe.airports.domain.IataCode;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class SlotReservationTest {

    private static final IataCode LIS = new IataCode("LIS");
    private static final Instant TEN = Instant.parse("2026-12-29T10:00:00Z");

    @Test
    void ensureDepartureUsesTheSlotsOfItsWholeHour() {
        assertEquals(TEN, SlotReservation.hourOf(Instant.parse("2026-12-29T10:59:59Z")));
    }

    @Test
    void ensureHourMustBeWhole() {
        assertThrows(InvalidSlotReservationException.class,
                () -> new SlotReservation("FO-1", LIS, Instant.parse("2026-12-29T10:30:00Z"), 1));
    }

    @Test
    void ensureFlightOperationAirportAndPositiveNumberAreRequired() {
        assertThrows(InvalidSlotReservationException.class, () -> new SlotReservation(" ", LIS, TEN, 1));
        assertThrows(InvalidSlotReservationException.class, () -> new SlotReservation("FO-1", null, TEN, 1));
        assertThrows(InvalidSlotReservationException.class, () -> new SlotReservation("FO-1", LIS, TEN, 0));
    }
}
