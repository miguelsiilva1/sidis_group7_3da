package aisafe.fleet.infrastructure.messaging;

import aisafe.fleet.domain.FleetUnavailableException;
import aisafe.fleet.infrastructure.resilience.AirportsRoutesResilience;
import aisafe.flights.application.SlotReservationPort;
import aisafe.shared.infrastructure.messaging.CommandBus;
import aisafe.shared.infrastructure.messaging.CommandReply;
import aisafe.shared.infrastructure.messaging.CommandUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.Map;

/**
 * {@link SlotReservationPort} over RabbitMQ: sends {@code slot.reserve} and {@code slot.release}
 * (step T2 of the SFO Saga and its compensation) to {@code airports-routes}. Both commands are
 * idempotent per flight operation id.
 */
@Component
@ConditionalOnProperty(name = "aisafe.events.enabled", havingValue = "true")
public class MessagingSlotReservation implements SlotReservationPort {

    private static final Logger log = LoggerFactory.getLogger(MessagingSlotReservation.class);
    static final String AIRPORTS_ROUTES = FleetProjections.AIRPORTS_ROUTES;
    static final String RESERVE_SLOT = "slot.reserve";
    static final String RELEASE_SLOT = "slot.release";

    private final CommandBus commands;
    private final ObjectMapper objectMapper;
    private final AirportsRoutesResilience resilience;

    @Autowired
    public MessagingSlotReservation(CommandBus commands, ObjectMapper objectMapper, AirportsRoutesResilience resilience) {
        this.commands = commands;
        this.objectMapper = objectMapper;
        this.resilience = resilience;
    }

    public MessagingSlotReservation(CommandBus commands, ObjectMapper objectMapper) {
        this(commands, objectMapper, null);
    }

    @Override
    public SlotReservationResult reserveSlot(String flightOperationId, String origin, String destination,
                                             String aircraftModel, Instant departure) {
        Map<String, Object> payload = Map.of(
                "flightOperationId", flightOperationId,
                "origin", origin,
                "destination", destination,
                "aircraftModel", aircraftModel,
                "departure", departure.toString()
        );
        CommandReply reply = send(RESERVE_SLOT, flightOperationId, payload);
        if (!reply.ok() || reply.body() == null) {
            log.warn("{} answered {} to {} for flight {}: {}",
                    AIRPORTS_ROUTES, reply.status(), RESERVE_SLOT, flightOperationId, reply.error());
            throw new FleetUnavailableException(AIRPORTS_ROUTES + " is not available, try again.");
        }
        return objectMapper.treeToValue(reply.body(), SlotReservationResult.class);
    }

    @Override
    public void releaseSlot(String flightOperationId) {
        CommandReply reply = send(RELEASE_SLOT, flightOperationId, Map.of("flightOperationId", flightOperationId));
        if (!reply.ok()) {
            log.warn("{} answered {} to {} for flight {}: {}",
                    AIRPORTS_ROUTES, reply.status(), RELEASE_SLOT, flightOperationId, reply.error());
            throw new FleetUnavailableException(AIRPORTS_ROUTES + " is not available, try again.");
        }
    }

    private CommandReply send(String type, String flightOperationId, Map<String, Object> payload) {
        if (resilience != null) {
            return resilience.execute(() -> sendOnce(type, flightOperationId, payload));
        }
        return sendOnce(type, flightOperationId, payload);
    }

    private CommandReply sendOnce(String type, String flightOperationId, Map<String, Object> payload) {
        try {
            return commands.sendIdempotent(AIRPORTS_ROUTES, type, payload);
        } catch (CommandUnavailableException e) {
            log.warn("{} did not answer {} for flight {}: {}", AIRPORTS_ROUTES, type, flightOperationId, e.getMessage());
            throw new FleetUnavailableException(AIRPORTS_ROUTES + " is not available, try again.");
        }
    }
}
