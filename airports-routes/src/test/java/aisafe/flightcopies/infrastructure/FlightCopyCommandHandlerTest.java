package aisafe.flightcopies.infrastructure;

import aisafe.flightcopies.application.RecordFlightCopyUseCase;
import aisafe.shared.infrastructure.messaging.CommandDispatcher;
import aisafe.shared.infrastructure.messaging.CommandHandler;
import aisafe.shared.infrastructure.messaging.CommandPayloads;
import aisafe.shared.infrastructure.messaging.Messaging;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/** Contract C5 over AMQP is flight-ops's alone, as step T2 is. */
class FlightCopyCommandHandlerTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final RecordFlightCopyUseCase useCase = mock(RecordFlightCopyUseCase.class);
    private final FlightCopyCommandHandler handler = new FlightCopyCommandHandler(useCase,
            new CommandPayloads(mapper, Validation.buildDefaultValidatorFactory().getValidator()));

    @Test
    void ensureAnotherServiceIsRefusedWith403AndNothingIsRecorded() {
        CommandDispatcher dispatcher = new CommandDispatcher(
                new StaticListableBeanFactory(Map.of("c5", handler)).getBeanProvider(CommandHandler.class),
                mapper, "airports-routes-0");
        MessageProperties properties = new MessageProperties();
        properties.setHeader(Messaging.COMMAND_TYPE_HEADER, FlightCopyCommandHandler.TYPE);
        properties.setReceivedUserId("aircraft-maintenance");

        Message reply = dispatcher.onCommand(new Message("{\"id\":\"f-1\"}".getBytes(StandardCharsets.UTF_8), properties));

        JsonNode answer = mapper.readTree(reply.getBody());
        assertEquals(403, answer.get("status").asInt());
        assertEquals("flight-ops", handler.onlyFrom());
        verifyNoInteractions(useCase);
    }
}
