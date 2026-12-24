package aisafe.slots.application;

import aisafe.airports.domain.AircraftCertificationRepository;
import aisafe.airports.domain.IataCode;
import aisafe.airports.domain.ModelName;
import aisafe.routes.domain.RouteStatus;
import aisafe.shared.application.UseCase;
import aisafe.slots.application.dtos.ReserveSlotRequest;
import aisafe.slots.application.dtos.SlotResult;
import aisafe.slots.domain.SlotReservation;
import aisafe.slots.domain.SlotReservationRepository;

import java.time.Instant;
import java.util.Optional;

import static aisafe.slots.application.dtos.SlotResult.Reason.*;

/**
 * Step T2 of the "Schedule Flight Operation" Saga, in Airports &amp; Routes: the route must be active,
 * both airports certified for the aircraft model, and a departure slot free at the origin in the
 * hour (UTC) of the departure. A rule that fails is an answer (REJECTED, with the reason), not an
 * error: the orchestrator then compensates the steps before.
 *
 * <p>Idempotent: the flight operation identifies the reservation, so a repeated request (the broker
 * delivers at least once) answers with the slot already held and takes no other, and a request of a
 * flight operation already released (compensated) is refused and takes none.</p>
 */
@UseCase
public class ReserveDepartureSlotUseCase {

    private final RouteDirectory routes;
    private final AircraftCertificationRepository certifications;
    private final SlotCapacities capacities;
    private final SlotReservationRepository reservations;

    public ReserveDepartureSlotUseCase(RouteDirectory routes, AircraftCertificationRepository certifications,
                                       SlotCapacities capacities, SlotReservationRepository reservations) {
        this.routes = routes;
        this.certifications = certifications;
        this.capacities = capacities;
        this.reservations = reservations;
    }

    public SlotResult execute(ReserveSlotRequest request) {
        String id = request.flightOperationId();
        if (reservations.isReleased(id)) {
            return released(id);
        }
        Optional<SlotReservation> held = reservations.findByFlightOperationId(id);
        if (held.isPresent()) {
            return SlotResult.reserved(held.get());
        }

        IataCode origin = new IataCode(request.origin());
        IataCode destination = new IataCode(request.destination());

        Optional<RouteStatus> status = routes.statusOf(origin.getCode(), destination.getCode());
        if (status.isEmpty()) {
            return SlotResult.rejected(id, ROUTE_NOT_FOUND, "No route " + origin.getCode() + " to " + destination.getCode());
        }
        if (status.get() != RouteStatus.ACTIVE) {
            return SlotResult.rejected(id, ROUTE_NOT_ACTIVE, "Route " + origin.getCode() + " to " + destination.getCode() + " is " + status.get());
        }

        ModelName model = new ModelName(request.aircraftModel());
        for (IataCode airport : new IataCode[]{origin, destination}) {
            if (!certifications.existsByAirportCodeAndAircraftModelName(airport, model)) {
                return SlotResult.rejected(id, AIRPORT_NOT_CERTIFIED,
                        airport.getCode() + " is not certified for " + model.getName());
            }
        }

        Instant hour = SlotReservation.hourOf(request.departure());
        int perHour = capacities.perHour(origin);
        for (int number = 1; number <= perHour; number++) {
            if (reservations.saveIfFree(new SlotReservation(id, origin, hour, number))) {
                return SlotResult.reserved(new SlotReservation(id, origin, hour, number));
            }
        }
        // A concurrent copy of this same request may have won the race: that is still a reservation
        // A release of it at the same moment is a refusal too
        return reservations.findByFlightOperationId(id)
                .map(SlotResult::reserved)
                .orElseGet(() -> reservations.isReleased(id) ? released(id) : SlotResult.rejected(id, NO_SLOT_AVAILABLE,
                        "All " + perHour + " slots of " + origin.getCode() + " at " + hour + " are taken"));
    }

    private static SlotResult released(String id) {
        return SlotResult.rejected(id, ALREADY_RELEASED, "Flight operation " + id + " was released (compensated) before");
    }
}
