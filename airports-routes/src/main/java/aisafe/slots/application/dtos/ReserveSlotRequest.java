package aisafe.slots.application.dtos;

import java.time.Instant;

/**
 * Step T2 of the SFO Saga: check the route and the airports, and reserve a departure slot.
 *
 * @param flightOperationId the flight operation being scheduled (identifies the reservation)
 * @param origin            departure airport (IATA)
 * @param destination       arrival airport (IATA)
 * @param aircraftModel     model of the aircraft instance, for the airports' certification
 * @param departure         scheduled departure (UTC instant)
 */
public record ReserveSlotRequest(String flightOperationId, String origin, String destination,
                                 String aircraftModel, Instant departure) {
}
