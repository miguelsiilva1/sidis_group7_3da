package aisafe.slots.infrastructure;

import aisafe.shared.infrastructure.messaging.CommandHandler;
import aisafe.shared.infrastructure.messaging.CommandPayloads;
import aisafe.slots.application.ReleaseDepartureSlotUseCase;
import aisafe.slots.application.dtos.ReleaseSlotRequest;
import aisafe.slots.application.dtos.SlotResult;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Compensation of step T2 of the SFO Saga over RabbitMQ: flight-ops asks Airports &amp; Routes to
 * release the departure slot of a flight operation. Idempotent: releasing a slot not held still
 * answers {@code RELEASED}.
 */
@Component
public class ReleaseSlotCommandHandler implements CommandHandler {

    public static final String TYPE = "slot.release";

    private final ReleaseDepartureSlotUseCase releaseDepartureSlot;
    private final CommandPayloads payloads;

    public ReleaseSlotCommandHandler(ReleaseDepartureSlotUseCase releaseDepartureSlot, CommandPayloads payloads) {
        this.releaseDepartureSlot = releaseDepartureSlot;
        this.payloads = payloads;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public String onlyFrom() {
        return "flight-ops";
    }

    @Override
    public SlotResult handle(JsonNode payload) {
        ReleaseSlotRequest request = payloads.read(payload, ReleaseSlotRequest.class);
        return releaseDepartureSlot.execute(request.flightOperationId());
    }
}
