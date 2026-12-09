package aisafe.slots.application;

import aisafe.airports.domain.IataCode;

/** How many departure slots per hour each airport has. */
public interface SlotCapacities {
    int perHour(IataCode airport);
}
