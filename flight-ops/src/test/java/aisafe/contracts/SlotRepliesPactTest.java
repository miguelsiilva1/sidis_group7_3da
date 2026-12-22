package aisafe.contracts;

import aisafe.fleet.infrastructure.messaging.MessagingSlotReservation;
import aisafe.flights.application.SlotReservationPort.SlotReservationResult;
import aisafe.shared.infrastructure.messaging.CommandBus;
import aisafe.shared.infrastructure.messaging.CommandReply;
import au.com.dius.pact.consumer.dsl.PactBuilder;
import au.com.dius.pact.consumer.dsl.PactDslJsonBody;
import au.com.dius.pact.consumer.junit5.PactConsumerTestExt;
import au.com.dius.pact.consumer.junit5.PactTestFor;
import au.com.dius.pact.consumer.junit5.ProviderType;
import au.com.dius.pact.core.model.PactSpecVersion;
import au.com.dius.pact.core.model.V4Interaction;
import au.com.dius.pact.core.model.V4Pact;
import au.com.dius.pact.core.model.annotations.Pact;
import au.com.dius.pact.core.model.annotations.PactDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The message contract of variant D1: the replies of airports-routes to step T2 of the SFO Saga. Each reply
 * of the contract goes through the code that reads it here ({@link MessagingSlotReservation}); airports-routes
 * proves that it sends them ({@code SlotRepliesProviderPactTest}).
 */
@ExtendWith(PactConsumerTestExt.class)
@PactTestFor(providerName = "airports-routes-replies", providerType = ProviderType.ASYNCH, pactVersion = PactSpecVersion.V4)
@PactDirectory("../pacts")
class SlotRepliesPactTest {

    private static final String INSTANT = "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z";
    private final ObjectMapper mapper = new ObjectMapper();

    @Pact(consumer = "flight-ops")
    V4Pact reserved(PactBuilder builder) {
        PactDslJsonBody reply = new PactDslJsonBody();
        reply.integerType("status", 200);
        reply.object("body")
                .stringValue("outcome", "RESERVED")
                .stringType("flightOperationId", "pact-1")
                .stringValue("airport", "OPO")
                .stringMatcher("hour", INSTANT, "2031-01-01T10:00:00Z")
                .integerType("slotNumber", 1)
                .closeObject();
        return message(builder, "a free slot at OPO", "the reply to slot.reserve: reserved", reply);
    }

    @Test
    @PactTestFor(pactMethod = "reserved")
    void goesOnWhenTheSlotIsReserved(V4Interaction.AsynchronousMessage message) {
        SlotReservationResult result = reserve(message);
        assertTrue(result.isReserved());
        assertEquals("OPO", result.airport());
        assertEquals(Instant.parse("2031-01-01T10:00:00Z"), result.hour());
        assertEquals(1, result.slotNumber());
    }

    @Pact(consumer = "flight-ops")
    V4Pact noSlot(PactBuilder builder) {
        return message(builder, "no free slot at OPO", "the reply to slot.reserve: no slot", rejected("NO_SLOT_AVAILABLE"));
    }

    @Test
    @PactTestFor(pactMethod = "noSlot")
    void compensatesWhenThereIsNoSlot(V4Interaction.AsynchronousMessage message) {
        assertRejected(message, "NO_SLOT_AVAILABLE");
    }

    @Pact(consumer = "flight-ops")
    V4Pact notCertified(PactBuilder builder) {
        return message(builder, "OPO is not certified for the model", "the reply to slot.reserve: airport not certified",
                rejected("AIRPORT_NOT_CERTIFIED"));
    }

    @Test
    @PactTestFor(pactMethod = "notCertified")
    void compensatesWhenTheAirportIsNotCertified(V4Interaction.AsynchronousMessage message) {
        assertRejected(message, "AIRPORT_NOT_CERTIFIED");
    }

    @Pact(consumer = "flight-ops")
    V4Pact notActive(PactBuilder builder) {
        return message(builder, "the route OPO-MAD is not active", "the reply to slot.reserve: route not active",
                rejected("ROUTE_NOT_ACTIVE"));
    }

    @Test
    @PactTestFor(pactMethod = "notActive")
    void compensatesWhenTheRouteIsNotActive(V4Interaction.AsynchronousMessage message) {
        assertRejected(message, "ROUTE_NOT_ACTIVE");
    }

    @Pact(consumer = "flight-ops")
    V4Pact released(PactBuilder builder) {
        PactDslJsonBody reply = new PactDslJsonBody();
        reply.integerType("status", 200);
        reply.object("body").stringValue("outcome", "RELEASED").stringType("flightOperationId", "pact-1").closeObject();
        return message(builder, "a slot held by the flight", "the reply to slot.release", reply);
    }

    @Test
    @PactTestFor(pactMethod = "released")
    void takesTheReleaseAsDone(V4Interaction.AsynchronousMessage message) {
        assertDoesNotThrow(() -> answering(message).releaseSlot("pact-1"));
    }

    private static PactDslJsonBody rejected(String reason) {
        PactDslJsonBody reply = new PactDslJsonBody();
        reply.integerType("status", 200);
        reply.object("body").stringValue("outcome", "REJECTED").stringType("flightOperationId", "pact-1")
                .stringValue("reason", reason).stringType("detail", "why").closeObject();
        return reply;
    }

    private static V4Pact message(PactBuilder builder, String state, String description, PactDslJsonBody reply) {
        return builder.given(state)
                .expectsToReceiveMessageInteraction(description,
                        message -> message.withContents(contents -> contents.withContent(reply)))
                .toPact();
    }

    private void assertRejected(V4Interaction.AsynchronousMessage message, String reason) {
        SlotReservationResult result = reserve(message);
        assertFalse(result.isReserved());
        assertEquals(reason, result.reason());
    }

    private SlotReservationResult reserve(V4Interaction.AsynchronousMessage message) {
        return answering(message).reserveSlot("pact-1", "OPO", "LIS", "Airbus A320neo", Instant.parse("2031-01-01T10:15:00Z"));
    }

    /** The bus reads the bytes of the reply just as {@link CommandBus} does with those that come from RabbitMQ. */
    private MessagingSlotReservation answering(V4Interaction.AsynchronousMessage message) {
        CommandBus bus = mock(CommandBus.class);
        when(bus.sendIdempotent(anyString(), anyString(), anyMap()))
                .thenReturn(mapper.readValue(message.contentsAsBytes(), CommandReply.class));
        return new MessagingSlotReservation(bus, mapper);
    }
}
