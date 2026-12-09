package aisafe.slots.infrastructure.persistence.jpa;

import aisafe.airports.domain.IataCode;
import aisafe.slots.application.SlotCapacities;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

/** Slots per hour from airport_slot_capacity, or {@code aisafe.slots.default-per-hour} for an airport without a row. */
@Repository
@Profile("jpa")
public class JpaSlotCapacities implements SlotCapacities {

    private final SpringDataAirportSlotCapacityRepository springRepo;
    private final int defaultPerHour;

    public JpaSlotCapacities(SpringDataAirportSlotCapacityRepository springRepo,
                             @Value("${aisafe.slots.default-per-hour:2}") int defaultPerHour) {
        this.springRepo = springRepo;
        this.defaultPerHour = defaultPerHour;
    }

    @Override
    public int perHour(IataCode airport) {
        return springRepo.findById(airport.getCode()).map(AirportSlotCapacityJpaEntity::getSlotsPerHour).orElse(defaultPerHour);
    }
}
