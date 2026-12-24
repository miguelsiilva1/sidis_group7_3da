package aisafe.slots.application;

import aisafe.airports.domain.AircraftCertificationRepository;
import aisafe.airports.domain.IataCode;
import aisafe.airports.domain.ModelName;
import aisafe.routes.domain.RouteStatus;
import aisafe.slots.application.dtos.ReserveSlotRequest;
import aisafe.slots.application.dtos.SlotResult;
import aisafe.slots.domain.SlotReservation;
import aisafe.slots.domain.SlotReservationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static aisafe.slots.application.dtos.SlotResult.Outcome.*;
import static aisafe.slots.application.dtos.SlotResult.Reason.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Step T2 (reserve) and its compensation (release), with the rules of the SFO Saga. */
class DepartureSlotUseCasesTest {

    private static final Instant DEPARTURE = Instant.parse("2026-12-29T10:42:00Z");

    private final RouteDirectory routes = mock(RouteDirectory.class);
    private final AircraftCertificationRepository certifications = mock(AircraftCertificationRepository.class);
    private final InMemorySlots slots = new InMemorySlots();
    private int perHour = 2;

    private final ReserveDepartureSlotUseCase reserve =
            new ReserveDepartureSlotUseCase(routes, certifications, airport -> perHour, slots);
    private final ReleaseDepartureSlotUseCase release = new ReleaseDepartureSlotUseCase(slots);

    @BeforeEach
    void activeRouteAndCertifiedAirports() {
        when(routes.statusOf("LIS", "OPO")).thenReturn(Optional.of(RouteStatus.ACTIVE));
        when(certifications.existsByAirportCodeAndAircraftModelName(any(), eq(new ModelName("A320")))).thenReturn(true);
    }

    private static ReserveSlotRequest request(String id) {
        return new ReserveSlotRequest(id, "LIS", "OPO", "A320", DEPARTURE);
    }

    @Test
    void ensureFreeSlotIsReservedInTheHourOfTheDeparture() {
        SlotResult result = reserve.execute(request("FO-1"));

        assertEquals(RESERVED, result.outcome());
        assertEquals("LIS", result.airport());
        assertEquals(Instant.parse("2026-12-29T10:00:00Z"), result.hour());
        assertEquals(1, result.slotNumber());
    }

    @Test
    void ensureRepeatedRequestAnswersWithTheSameSlot() {
        SlotResult first = reserve.execute(request("FO-1"));
        SlotResult again = reserve.execute(request("FO-1"));

        assertEquals(first, again);
        assertEquals(1, slots.findAll().size());
    }

    @Test
    void ensureFullHourIsRejected() {
        reserve.execute(request("FO-1"));
        reserve.execute(request("FO-2"));

        SlotResult third = reserve.execute(request("FO-3"));

        assertEquals(REJECTED, third.outcome());
        assertEquals(NO_SLOT_AVAILABLE, third.reason());
    }

    @Test
    void ensureMissingRouteIsRejected() {
        when(routes.statusOf("LIS", "OPO")).thenReturn(Optional.empty());

        assertEquals(ROUTE_NOT_FOUND, reserve.execute(request("FO-1")).reason());
    }

    @Test
    void ensureInactiveRouteIsRejected() {
        when(routes.statusOf("LIS", "OPO")).thenReturn(Optional.of(RouteStatus.SUSPENDED));

        assertEquals(ROUTE_NOT_ACTIVE, reserve.execute(request("FO-1")).reason());
    }

    @Test
    void ensureDestinationNotCertifiedForTheModelIsRejected() {
        when(certifications.existsByAirportCodeAndAircraftModelName(new IataCode("OPO"), new ModelName("A320"))).thenReturn(false);

        SlotResult result = reserve.execute(request("FO-1"));

        assertEquals(AIRPORT_NOT_CERTIFIED, result.reason());
        assertTrue(result.detail().startsWith("OPO"));
        assertTrue(slots.findAll().isEmpty());
    }

    @Test
    void ensureReleaseFreesTheSlotForAnotherFlight() {
        perHour = 1;
        reserve.execute(request("FO-1"));

        assertEquals(RELEASED, release.execute("FO-1").outcome());
        assertEquals(RESERVED, reserve.execute(request("FO-2")).outcome());
    }

    @Test
    void ensureReleaseOfASlotNotHeldStillAnswersReleased() {
        assertEquals(RELEASED, release.execute("FO-never").outcome());
        assertEquals(RELEASED, release.execute("FO-never").outcome());
    }

    @Test
    void ensureReservationRepeatedAfterTheReleaseTakesNoSlot() {
        reserve.execute(request("FO-1"));
        release.execute("FO-1");

        SlotResult late = reserve.execute(request("FO-1"));

        assertEquals(REJECTED, late.outcome());
        assertEquals(ALREADY_RELEASED, late.reason());
        assertTrue(slots.findAll().isEmpty());
    }

    @Test
    void ensureReservationArrivingAfterItsReleaseTakesNoSlot() {
        release.execute("FO-1");

        assertEquals(ALREADY_RELEASED, reserve.execute(request("FO-1")).reason());
        assertTrue(slots.findAll().isEmpty());
    }

    /** Keeps the rules of the real store: one slot per number, one slot per flight operation, none once released. */
    private static class InMemorySlots implements SlotReservationRepository {
        private final List<SlotReservation> held = new ArrayList<>();
        private final Set<String> released = new HashSet<>();

        @Override
        public Optional<SlotReservation> findByFlightOperationId(String id) {
            return held.stream().filter(r -> r.getFlightOperationId().equals(id)).findFirst();
        }

        @Override
        public boolean saveIfFree(SlotReservation r) {
            boolean taken = released.contains(r.getFlightOperationId()) || held.stream().anyMatch(h -> h.getFlightOperationId().equals(r.getFlightOperationId())
                    || (h.getAirport().equals(r.getAirport()) && h.getHour().equals(r.getHour()) && h.getSlotNumber() == r.getSlotNumber()));
            if (!taken) held.add(r);
            return !taken;
        }

        @Override public long count() { return held.size(); }
        @Override public List<SlotReservation> findAll() { return List.copyOf(held); }
        @Override public SlotReservation save(SlotReservation r) { held.add(r); return r; }
        @Override public void delete(SlotReservation r) { held.removeIf(h -> h.getFlightOperationId().equals(r.getFlightOperationId())); }
        @Override public void release(String id) { released.add(id); held.removeIf(h -> h.getFlightOperationId().equals(id)); }
        @Override public boolean isReleased(String id) { return released.contains(id); }
    }
}
