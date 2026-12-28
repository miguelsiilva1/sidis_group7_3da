package aisafe.slots.infrastructure;

import aisafe.shared.infrastructure.messaging.CommandHandler;
import aisafe.shared.infrastructure.messaging.CommandPayloads;
import aisafe.slots.application.ReserveDepartureSlotUseCase;
import aisafe.slots.application.dtos.ReserveSlotRequest;
import aisafe.slots.application.dtos.SlotResult;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Step T2 of the SFO Saga over RabbitMQ: flight-ops asks Airports &amp; Routes to check the route
 * and airport certifications and reserve a departure slot. Idempotent per flight operation id.
 */
@Component
public class ReserveSlotCommandHandler implements CommandHandler {

    public static final String TYPE = "slot.reserve";

    private final ReserveDepartureSlotUseCase reserveDepartureSlot;
    private final CommandPayloads payloads;

    public ReserveSlotCommandHandler(ReserveDepartureSlotUseCase reserveDepartureSlot, CommandPayloads payloads) {
        this.reserveDepartureSlot = reserveDepartureSlot;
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
        return reserveDepartureSlot.execute(payloads.read(payload, ReserveSlotRequest.class));
    }
}
