package aisafe.flights.application;

import aisafe.fleet.application.Fleet;
import aisafe.fleet.domain.AircraftInfo;
import aisafe.fleet.domain.AircraftNotFoundException;
import aisafe.fleet.domain.FleetConflictException;
import aisafe.fleet.domain.FleetUnavailableException;
import aisafe.fleet.domain.FlightCopy;
import aisafe.fleet.domain.RouteConflictException;
import aisafe.fleet.domain.RouteInfo;
import aisafe.fleet.domain.RouteNotFoundException;
import aisafe.flights.application.SlotReservationPort.SlotReservationResult;
import aisafe.flights.application.dtos.FlightResponse;
import aisafe.flights.application.dtos.ScheduleFlightRequest;
import aisafe.flights.domain.AircraftIncompatibilityException;
import aisafe.flights.domain.AircraftUnavailableException;
import aisafe.flights.domain.FlightStatus;
import aisafe.flights.domain.IataCode;
import aisafe.flights.domain.RegistrationNumber;
import aisafe.flights.domain.SagaStep;
import aisafe.flights.domain.ScheduledFlight;
import aisafe.flights.domain.ScheduledFlightRepository;
import aisafe.shared.application.UseCase;
import aisafe.shared.application.Versioned;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.client.RestClientException;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@UseCase
public class ScheduleFlightUseCase {

    private static final Logger log = LoggerFactory.getLogger(ScheduleFlightUseCase.class);

    private final ScheduledFlightRepository scheduledFlightRepository;
    private final FlightsAcrossReplicas flightsAcrossReplicas;
    private final Fleet fleet;
    private final SagaCompensationPort sagaCompensationPort;
    private final SagaStatePort sagaStatePort;
    private final SlotReservationPort slotReservationPort;
    private final ConcurrentHashMap<String, Object> aircraftLocks = new ConcurrentHashMap<>();

    @Autowired
    public ScheduleFlightUseCase(ScheduledFlightRepository scheduledFlightRepository,
                                 FlightsAcrossReplicas flightsAcrossReplicas,
                                 Fleet fleet,
                                 SagaCompensationPort sagaCompensationPort,
                                 ObjectProvider<SagaStatePort> sagaStatePortProvider,
                                 ObjectProvider<SlotReservationPort> slotReservationPortProvider) {
        this(scheduledFlightRepository, flightsAcrossReplicas, fleet, sagaCompensationPort,
                sagaStatePortProvider != null ? sagaStatePortProvider.getIfAvailable() : null,
                slotReservationPortProvider != null ? slotReservationPortProvider.getIfAvailable() : null);
    }

    public ScheduleFlightUseCase(ScheduledFlightRepository scheduledFlightRepository,
                                 FlightsAcrossReplicas flightsAcrossReplicas,
                                 Fleet fleet,
                                 SagaCompensationPort sagaCompensationPort) {
        this(scheduledFlightRepository, flightsAcrossReplicas, fleet, sagaCompensationPort,
                (SagaStatePort) null, (SlotReservationPort) null);
    }

    ScheduleFlightUseCase(ScheduledFlightRepository scheduledFlightRepository,
                          FlightsAcrossReplicas flightsAcrossReplicas,
                          Fleet fleet,
                          SagaCompensationPort sagaCompensationPort,
                          SagaStatePort sagaStatePort,
                          SlotReservationPort slotReservationPort) {
        this.scheduledFlightRepository = scheduledFlightRepository;
        this.flightsAcrossReplicas = flightsAcrossReplicas;
        this.fleet = fleet;
        this.sagaCompensationPort = sagaCompensationPort;
        this.sagaStatePort = sagaStatePort;
        this.slotReservationPort = slotReservationPort;
    }

    public FlightResponse execute(ScheduleFlightRequest request) {
        String sagaId = UUID.randomUUID().toString();
        try (MDC.MDCCloseable ignored = MDC.putCloseable("sagaId", sagaId)) {
            return runSaga(sagaId, request);
        }
    }

    private FlightResponse runSaga(String sagaId, ScheduleFlightRequest request) {
        String aircraftId = request.aircraftId().trim().toUpperCase();
        String origin = request.originIataCode().trim().toUpperCase();
        String destination = request.destinationIataCode().trim().toUpperCase();

        // Pre-checks: route (C2) and aircraft (C1)
        RouteInfo route = fleet.findRoute(origin, destination)
                .orElseThrow(() -> new RouteNotFoundException(origin, destination));

        if (route.status() != null && !"ACTIVE".equalsIgnoreCase(route.status())) {
            throw new RouteConflictException("Route " + origin + " -> " + destination + " is not active.");
        }

        AircraftInfo aircraft = fleet.findAircraft(aircraftId)
                .orElseThrow(() -> new AircraftNotFoundException(aircraftId));

        if ("UNDER_MAINTENANCE".equalsIgnoreCase(aircraft.status()) || "INACTIVE".equalsIgnoreCase(aircraft.status())) {
            throw new AircraftUnavailableException(aircraftId);
        }
        if (aircraft.seatCapacity() != null && route.minimumCapacity() != null
                && aircraft.seatCapacity() < route.minimumCapacity()) {
            throw new AircraftIncompatibilityException("Aircraft capacity (" + aircraft.seatCapacity()
                    + ") is less than the route minimum capacity (" + route.minimumCapacity() + ").");
        }
        if (aircraft.range() != null && route.minimumRange() != null
                && aircraft.range() < route.minimumRange()) {
            throw new AircraftIncompatibilityException("Aircraft range (" + aircraft.range()
                    + ") is less than the route minimum range (" + route.minimumRange() + ").");
        }
        if (route.distanceKm() != null && aircraft.range() != null
                && route.distanceKm() > aircraft.range()) {
            throw new AircraftIncompatibilityException("Route distance exceeds aircraft maximum range.");
        }

        // T1 (compensable): isolation countermeasures (per-aircraft guard + overlap check against
        // both scheduled flights and in-progress Sagas + semantic lock in PENDING state).
        ScheduledFlight saved;
        Object lock = aircraftLocks.computeIfAbsent(aircraftId, k -> new Object());
        synchronized (lock) {
            boolean overlappingFlight = flightsAcrossReplicas.findAll().stream()
                    .map(Versioned::value)
                    .filter(f -> f.getAircraftRegistrationNumber().getNumber().equalsIgnoreCase(aircraftId))
                    .filter(f -> f.getStatus() != FlightStatus.CANCELED)
                    .anyMatch(f -> f.getDepartureDateTime().isBefore(request.arrivalDateTime())
                            && f.getArrivalDateTime().isAfter(request.departureDateTime()));
            boolean overlappingSaga = sagaStatePort != null && sagaStatePort.hasOverlappingInProgressSaga(
                    aircraftId, request.departureDateTime(), request.arrivalDateTime());
            if (overlappingFlight || overlappingSaga) {
                throw new AircraftUnavailableException(aircraftId);
            }

            RegistrationNumber regNum = new RegistrationNumber(aircraftId);
            ScheduledFlight scheduledFlight = new ScheduledFlight(
                    request.departureDateTime(),
                    request.arrivalDateTime(),
                    FlightStatus.PENDING,
                    new IataCode(origin),
                    new IataCode(destination),
                    regNum
            );
            saved = scheduledFlightRepository.save(scheduledFlight);
            if (sagaStatePort != null) {
                sagaStatePort.startSaga(sagaId, String.valueOf(saved.getId()), aircraftId, aircraft.model(),
                        origin, destination, saved.getDepartureDateTime(), saved.getArrivalDateTime());
            }
        }

        String flightId = String.valueOf(saved.getId());
        boolean slotReserved = false;

        // T2 (compensable): Airports & Routes — verify route, airport certifications and reserve departure slot.
        if (slotReservationPort != null) {
            try {
                SlotReservationResult slot = slotReservationPort.reserveSlot(
                        flightId, origin, destination, aircraft.model(), saved.getDepartureDateTime().toInstant());
                if (!slot.isReserved()) {
                    String reason = slot.detail() != null ? slot.detail() : "Slot reservation rejected: " + slot.reason();
                    compensateT1(sagaId, saved, reason);
                    throw new RouteConflictException(reason);
                }
                slotReserved = true;
                if (sagaStatePort != null) {
                    sagaStatePort.markSlotReserved(sagaId, slot);
                }
            } catch (FleetUnavailableException e) {
                compensateT1(sagaId, saved, e.getMessage());
                throw e;
            }
        }

        FlightCopy copy = new FlightCopy(
                flightId,
                saved.getDepartureDateTime(),
                saved.getArrivalDateTime(),
                "SCHEDULED",
                origin,
                destination,
                aircraftId,
                saved.getVersion() != null ? saved.getVersion() : 1L
        );

        // T3 (compensable/pivot): reserve aircraft instance in aircraft-maintenance (C4).
        try {
            fleet.sendFlightToAircraft(copy);
            if (sagaStatePort != null) {
                sagaStatePort.markAircraftReserved(sagaId);
            }
        } catch (FleetConflictException e) {
            compensateT2(sagaId, flightId, slotReserved, e.getMessage());
            compensateT1(sagaId, saved, e.getMessage());
            throw new AircraftUnavailableException(aircraftId);
        } catch (FleetUnavailableException e) {
            compensateT2(sagaId, flightId, slotReserved, e.getMessage());
            compensateT1(sagaId, saved, e.getMessage());
            throw e;
        }

        // Notify airports-routes with flight copy (C5, kept for Assignment 2 read model / popularity).
        try {
            fleet.sendFlightToRoutes(copy);
        } catch (FleetConflictException e) {
            compensateAircraftMaintenance(sagaId, saved, copy, e.getMessage());
            compensateT2(sagaId, flightId, slotReserved, e.getMessage());
            compensateT1(sagaId, saved, e.getMessage());
            throw new RouteConflictException("Route " + origin + " -> " + destination + " is unavailable or inactive.");
        } catch (FleetUnavailableException e) {
            compensateAircraftMaintenance(sagaId, saved, copy, e.getMessage());
            compensateT2(sagaId, flightId, slotReserved, e.getMessage());
            compensateT1(sagaId, saved, e.getMessage());
            throw e;
        }

        // T4 (retriable): mark flight operation SCHEDULED and complete Saga.
        saved.markScheduled();
        saved = scheduledFlightRepository.save(saved);
        if (sagaStatePort != null) {
            sagaStatePort.markCompleted(sagaId);
        }
        return FlightResponse.from(saved);
    }

    private void compensateT1(String sagaId, ScheduledFlight saved, String reason) {
        if (sagaStatePort != null) {
            sagaStatePort.markCompensating(sagaId, SagaStep.COMPENSATE_T1, reason);
        }
        saved.cancel();
        scheduledFlightRepository.save(saved);
        if (sagaStatePort != null) {
            sagaStatePort.markCompensated(sagaId, reason);
        }
    }

    private void compensateT2(String sagaId, String flightId, boolean slotReserved, String reason) {
        if (!slotReserved || slotReservationPort == null) {
            return;
        }
        if (sagaStatePort != null) {
            sagaStatePort.markCompensating(sagaId, SagaStep.COMPENSATE_T2, reason);
        }
        try {
            slotReservationPort.releaseSlot(flightId);
        } catch (FleetUnavailableException | RestClientException e) {
            // SagaRecoveryService retries any Saga still holding a reserved slot
            log.warn("Could not release slot for flight {} immediately during compensation of Saga {}: {}",
                    flightId, sagaId, e.getMessage());
        }
    }

    private void compensateAircraftMaintenance(String sagaId, ScheduledFlight saved, FlightCopy copy, String reason) {
        if (sagaStatePort != null) {
            sagaStatePort.markCompensating(sagaId, SagaStep.COMPENSATE_T3, reason);
        }
        long compVersion = (saved.getVersion() != null ? saved.getVersion() : 1L) + 1;
        FlightCopy canceledCopy = new FlightCopy(
                copy.id(),
                copy.departureDateTime(),
                copy.arrivalDateTime(),
                "CANCELED",
                copy.originIataCode(),
                copy.destinationIataCode(),
                copy.aircraftRegistration(),
                compVersion
        );
        try {
            fleet.sendFlightToAircraft(canceledCopy);
        } catch (FleetUnavailableException | RestClientException e) {
            sagaCompensationPort.recordFailedCompensation(canceledCopy, "AIRCRAFT", e.getMessage());
        }
    }
}
