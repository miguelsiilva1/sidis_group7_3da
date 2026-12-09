package aisafe.slots.domain;

import aisafe.shared.domain.DomainException;

public class InvalidSlotReservationException extends DomainException {
    public InvalidSlotReservationException(String message) {
        super(message);
    }
}
