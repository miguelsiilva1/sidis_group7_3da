package aisafe.fleet.infrastructure.messaging;

import aisafe.fleet.domain.FleetUnavailableException;
import aisafe.flights.application.SlotReservationPort.SlotReservationResult;
import aisafe.shared.infrastructure.messaging.CommandBus;
import aisafe.shared.infrastructure.messaging.CommandReply;
import aisafe.shared.infrastructure.messaging.CommandUnavailableException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MessagingSlotReservationTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void reserveSlotSendsIdempotentCommandAndParsesResult() {
        CommandBus bus = mock(CommandBus.class);
        MessagingSlotReservation adapter = new MessagingSlotReservation(bus, mapper);
        Instant dep = Instant.parse("2026-12-22T10:15:00Z");
        Instant hour = Instant.parse("2026-12-22T10:00:00Z");

        SlotReservationResult expected = new SlotReservationResult("RESERVED", "42", "OPO", hour, 1, null, "Slot 1");
        when(bus.sendIdempotent(eq("airports-routes"), eq("slot.reserve"), anyMap()))
                .thenReturn(new CommandReply(200, mapper.valueToTree(expected), null));

        SlotReservationResult result = adapter.reserveSlot("42", "OPO", "LIS", "A320", dep);

        assertTrue(result.isReserved());
        assertEquals(expected, result);
        verify(bus).sendIdempotent("airports-routes", "slot.reserve", Map.of(
                "flightOperationId", "42",
                "origin", "OPO",
                "destination", "LIS",
                "aircraftModel", "A320",
                "departure", dep.toString()
        ));
    }

    @Test
    void releaseSlotSendsIdempotentCommand() {
        CommandBus bus = mock(CommandBus.class);
        MessagingSlotReservation adapter = new MessagingSlotReservation(bus, mapper);
        SlotReservationResult released = new SlotReservationResult("RELEASED", "42", null, null, null, null, "No slot held");
        when(bus.sendIdempotent("airports-routes", "slot.release", Map.of("flightOperationId", "42")))
                .thenReturn(new CommandReply(200, mapper.valueToTree(released), null));

        adapter.releaseSlot("42");

        verify(bus).sendIdempotent("airports-routes", "slot.release", Map.of("flightOperationId", "42"));
    }

    @Test
    void throwsFleetUnavailableWhenCommandTimesOut() {
        CommandBus bus = mock(CommandBus.class);
        MessagingSlotReservation adapter = new MessagingSlotReservation(bus, mapper);
        when(bus.sendIdempotent(eq("airports-routes"), eq("slot.reserve"), anyMap()))
                .thenThrow(new CommandUnavailableException("timeout"));

        assertThrows(FleetUnavailableException.class,
                () -> adapter.reserveSlot("42", "OPO", "LIS", "A320", Instant.parse("2026-12-22T10:15:00Z")));
    }
}
