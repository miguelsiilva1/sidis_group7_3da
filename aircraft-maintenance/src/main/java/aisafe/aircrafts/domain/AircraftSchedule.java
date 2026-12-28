package aisafe.aircrafts.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * What an aircraft is booked for, as its events tell it: the decision taken for each flight that
 * asked for it (step T3 of the SFO Saga), and the windows of its planned maintenance.
 *
 * <p>The decision is kept per flight, whatever it was, so a flight that asks again (a repeated
 * message) gets the same answer, and a release that arrives before its reservation keeps the
 * reservation from ever being taken.</p>
 */
public record AircraftSchedule(Map<String, Booking> flights, Map<String, Window> maintenance) {

    /** Minimum time between two operations of the same aircraft: 30 + G minutes, G = 7 (Table 1). */
    public static final Duration TURNAROUND = Duration.ofMinutes(37);

    /** Variant R1: at most this many flight operations per aircraft on one calendar day (UTC). */
    public static final int MAX_FLIGHTS_PER_DAY = 4;

    public static final AircraftSchedule EMPTY = new AircraftSchedule(Map.of(), Map.of());

    public AircraftSchedule {
        flights = flights == null ? Map.of() : Map.copyOf(flights);
        maintenance = maintenance == null ? Map.of() : Map.copyOf(maintenance);
    }

    /** From {@code start} (inclusive) to {@code end} (exclusive). */
    public record Window(Instant start, Instant end) {

        public Window {
            if (start == null || end == null || !end.isAfter(start)) {
                throw new IllegalArgumentException("A window ends after it starts: " + start + " to " + end);
            }
        }

        public boolean overlaps(Window other) {
            return start.isBefore(other.end) && other.start.isBefore(end);
        }

        Window widenedBy(Duration margin) {
            return new Window(start.minus(margin), end.plus(margin));
        }

        LocalDate day() {
            return start.atOffset(ZoneOffset.UTC).toLocalDate();
        }
    }

    public enum Decision { RESERVED, REFUSED, RELEASED }

    /** The decision for one flight; {@code reason} only when refused. */
    public record Booking(Window window, Decision decision, String reason) {
    }

    public Optional<Booking> booking(String flightId) {
        return Optional.ofNullable(flights.get(flightId));
    }

    /**
     * Why the aircraft cannot take a flight in {@code window}, if it cannot: another of its flights
     * closer than the turnaround, already {@value #MAX_FLIGHTS_PER_DAY} flights departing that day,
     * or maintenance planned in the window.
     */
    public Optional<String> refusalFor(Window window) {
        long sameDay = 0;
        for (Map.Entry<String, Booking> other : flights.entrySet()) {
            Booking booking = other.getValue();
            if (booking.decision() != Decision.RESERVED) {
                continue;
            }
            if (booking.window().widenedBy(TURNAROUND).overlaps(window)) {
                return Optional.of("Less than " + TURNAROUND.toMinutes() + " minutes from flight " + other.getKey()
                        + " of the same aircraft (" + booking.window().start() + " to " + booking.window().end() + ")");
            }
            if (booking.window().day().equals(window.day())) {
                sameDay++;
            }
        }
        if (sameDay >= MAX_FLIGHTS_PER_DAY) {
            return Optional.of("The aircraft already has " + MAX_FLIGHTS_PER_DAY + " flights on " + window.day()
                    + " (UTC), the most it may take in one day");
        }
        for (Map.Entry<String, Window> planned : maintenance.entrySet()) {
            if (planned.getValue().overlaps(window)) {
                return Optional.of("Maintenance " + planned.getKey() + " is planned from " + planned.getValue().start()
                        + " to " + planned.getValue().end());
            }
        }
        return Optional.empty();
    }

    AircraftSchedule withBooking(String flightId, Booking booking) {
        Map<String, Booking> changed = new LinkedHashMap<>(flights);
        changed.put(flightId, booking);
        return new AircraftSchedule(changed, maintenance);
    }

    /** @param window null: no maintenance planned for that record any more */
    AircraftSchedule withMaintenance(String recordId, Window window) {
        Map<String, Window> changed = new LinkedHashMap<>(maintenance);
        if (window == null) {
            changed.remove(recordId);
        } else {
            changed.put(recordId, window);
        }
        return new AircraftSchedule(flights, changed);
    }
}
