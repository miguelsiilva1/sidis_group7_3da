package aisafe.slots.infrastructure.slotstore;

import aisafe.airports.domain.IataCode;
import aisafe.slots.application.SlotCapacities;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;

/** Slots per hour from airport_slot_capacity, or {@code aisafe.slots.default-per-hour} for an airport without a row. */
@Repository
public class JdbcSlotCapacities implements SlotCapacities {

    private final SlotDatabase database;
    private final int defaultPerHour;

    public JdbcSlotCapacities(SlotDatabase database,
                              @Value("${aisafe.slots.default-per-hour:2}") int defaultPerHour) {
        this.database = database;
        this.defaultPerHour = defaultPerHour;
    }

    @Override
    public int perHour(IataCode airport) {
        return database.jdbc().sql("SELECT slots_per_hour FROM airport_slot_capacity WHERE airport_code = ?")
                .param(airport.getCode())
                .query(Integer.class).optional().orElse(defaultPerHour);
    }
}
