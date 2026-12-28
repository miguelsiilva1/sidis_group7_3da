package aisafe.slots.infrastructure;

import aisafe.shared.infrastructure.messaging.CommandPayloads;
import aisafe.slots.application.ReleaseDepartureSlotUseCase;
import aisafe.slots.application.ReserveDepartureSlotUseCase;
import aisafe.slots.application.dtos.ReserveSlotRequest;
import aisafe.slots.application.dtos.SlotResult;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SlotCommandHandlersTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final CommandPayloads payloads = new CommandPayloads(mapper, Validation.buildDefaultValidatorFactory().getValidator());

    @Test
    void reserveSlotCommandDelegatesToUseCase() {
        ReserveDepartureSlotUseCase useCase = mock(ReserveDepartureSlotUseCase.class);
        ReserveSlotCommandHandler handler = new ReserveSlotCommandHandler(useCase, payloads);

        Instant departure = Instant.parse("2026-12-20T10:15:00Z");
        ReserveSlotRequest expectedReq = new ReserveSlotRequest("FL-1", "OPO", "LIS", "A320", departure);
        SlotResult expectedRes = new SlotResult(
                SlotResult.Outcome.RESERVED, "FL-1", "OPO",
                Instant.parse("2026-12-20T10:00:00Z"), 1, null, "Slot 1 at OPO");
        when(useCase.execute(expectedReq)).thenReturn(expectedRes);

        JsonNode json = mapper.valueToTree(expectedReq);
        SlotResult result = handler.handle(json);

        assertEquals("slot.reserve", handler.type());
        assertEquals(expectedRes, result);
        verify(useCase).execute(expectedReq);
    }

    @Test
    void releaseSlotCommandDelegatesToUseCase() {
        ReleaseDepartureSlotUseCase useCase = mock(ReleaseDepartureSlotUseCase.class);
        ReleaseSlotCommandHandler handler = new ReleaseSlotCommandHandler(useCase, payloads);

        SlotResult expectedRes = SlotResult.released("FL-1");
        when(useCase.execute("FL-1")).thenReturn(expectedRes);

        JsonNode json = mapper.readTree("{\"flightOperationId\":\"FL-1\"}");
        SlotResult result = handler.handle(json);

        assertEquals("slot.release", handler.type());
        assertEquals(expectedRes, result);
        verify(useCase).execute("FL-1");
    }
}
