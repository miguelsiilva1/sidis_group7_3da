package aisafe.contracts;

import aisafe.airports.domain.IataCode;
import aisafe.routes.domain.Route;
import aisafe.routes.domain.RouteRepository;
import aisafe.routes.domain.RouteStatus;
import aisafe.shared.infrastructure.messaging.CommandDispatcher;
import aisafe.shared.infrastructure.messaging.CommandHandler;
import aisafe.shared.infrastructure.messaging.Messaging;
import aisafe.slots.application.ReserveDepartureSlotUseCase;
import aisafe.slots.application.dtos.ReserveSlotRequest;
import aisafe.slots.application.dtos.SlotResult;
import au.com.dius.pact.provider.PactVerifyProvider;
import au.com.dius.pact.provider.junit5.MessageTestTarget;
import au.com.dius.pact.provider.junit5.PactVerificationContext;
import au.com.dius.pact.provider.junit5.PactVerificationInvocationContextProvider;
import au.com.dius.pact.provider.junitsupport.Provider;
import au.com.dius.pact.provider.junitsupport.State;
import au.com.dius.pact.provider.junitsupport.loader.PactFolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * The replies of this service to step T2 of the SFO Saga are those that flight-ops expects (variant D1; the
 * contract comes from {@code SlotRepliesPactTest} of flight-ops). Each command goes through the
 * {@link CommandDispatcher}, as when RabbitMQ delivers it, down to the database.
 */
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:pact-replies", "aisafe.slot-store.url=jdbc:h2:mem:pact-replies-slots;MODE=PostgreSQL;DB_CLOSE_DELAY=-1"})
@Provider("airports-routes-replies")
@PactFolder("../pacts")
class SlotRepliesProviderPactTest {

    private static final String CERTIFIED = "Airbus A320neo";
    /** An hour for the state without slots, so that it does not take those of the others. */
    private static final String FULL_HOUR = "2031-01-02T10:15:00Z";

    @Autowired private ObjectProvider<CommandHandler> handlers;
    @Autowired private ObjectMapper mapper;
    @Autowired private RouteRepository routes;
    @Autowired private ReserveDepartureSlotUseCase reserveSlot;

    @BeforeEach
    void setUp(PactVerificationContext context) {
        context.setTarget(new MessageTestTarget(List.of("aisafe.contracts")));
    }

    @TestTemplate
    @ExtendWith(PactVerificationInvocationContextProvider.class)
    void repliesAsAgreed(PactVerificationContext context) {
        context.verifyInteraction();
    }

    @State({"a free slot at OPO", "OPO is not certified for the model"})
    void asSeeded() {
    }

    @State("a slot held by the flight")
    void slotHeld() {
        reserveSlot.execute(new ReserveSlotRequest("pact-held", "OPO", "LIS", CERTIFIED, Instant.parse("2031-01-01T10:15:00Z")));
    }

    @State("no free slot at OPO")
    void noSlotLeft() {
        SlotResult result;
        int flight = 0;
        do {
            result = reserveSlot.execute(new ReserveSlotRequest("pact-full-" + flight++, "OPO", "LIS", CERTIFIED, Instant.parse(FULL_HOUR)));
        } while (result.outcome() == SlotResult.Outcome.RESERVED);
    }

    @State("the route OPO-MAD is not active")
    void routeNotActive() {
        Route route = routes.findByOriginAndDestination(new IataCode("OPO"), new IataCode("MAD")).orElseThrow();
        route.changeStatus(RouteStatus.INACTIVE);
        routes.save(route);
    }

    @PactVerifyProvider("the reply to slot.reserve: reserved")
    String reserved() {
        return replyToReserve("pact-reserved", "LIS", CERTIFIED, "2031-01-01T10:15:00Z");
    }

    @PactVerifyProvider("the reply to slot.reserve: no slot")
    String noSlot() {
        return replyToReserve("pact-no-slot", "LIS", CERTIFIED, FULL_HOUR);
    }

    @PactVerifyProvider("the reply to slot.reserve: airport not certified")
    String notCertified() {
        return replyToReserve("pact-not-certified", "LIS", "Boeing 737 MAX", "2031-01-01T10:15:00Z");
    }

    @PactVerifyProvider("the reply to slot.reserve: route not active")
    String notActive() {
        return replyToReserve("pact-not-active", "MAD", CERTIFIED, "2031-01-01T10:15:00Z");
    }

    @PactVerifyProvider("the reply to slot.release")
    String released() {
        return replyTo("slot.release", Map.of("flightOperationId", "pact-held"));
    }

    private String replyToReserve(String flight, String destination, String model, String departure) {
        return replyTo("slot.reserve", Map.of("flightOperationId", flight, "origin", "OPO", "destination", destination,
                "aircraftModel", model, "departure", departure));
    }

    private String replyTo(String command, Map<String, Object> payload) {
        MessageProperties properties = new MessageProperties();
        properties.setHeader(Messaging.COMMAND_TYPE_HEADER, command);
        properties.setReceivedUserId("flight-ops");
        Message reply = new CommandDispatcher(handlers, mapper, "airports-routes-0")
                .onCommand(new Message(mapper.writeValueAsBytes(payload), properties));
        return new String(reply.getBody(), StandardCharsets.UTF_8);
    }
}
