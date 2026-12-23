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
import aisafe.flights.application.dtos.FlightV3Response;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

@UseCase
public class ScheduleFlightUseCase {

    private static final Logger log = LoggerFactory.getLogger(ScheduleFlightUseCase.class);

    private final ScheduledFlightRepository scheduledFlightRepository;
    private final FlightsAcrossReplicas flightsAcrossReplicas;
    private final Fleet fleet;
    private final SagaCompensationPort sagaCompensationPort;
    private final SagaStatePort sagaStatePort;
    private final SlotReservationPort slotReservationPort;
    private final SagaMetricsPort sagaMetrics;
    private final TransactionTemplate stepTx;
    private final ConcurrentHashMap<String, Object> aircraftLocks = new ConcurrentHashMap<>();

    @Autowired
    public ScheduleFlightUseCase(ScheduledFlightRepository scheduledFlightRepository,
                                 FlightsAcrossReplicas flightsAcrossReplicas,
                                 Fleet fleet,
                                 SagaCompensationPort sagaCompensationPort,
                                 ObjectProvider<SagaStatePort> sagaStatePortProvider,
                                 ObjectProvider<SlotReservationPort> slotReservationPortProvider,
                                 ObjectProvider<PlatformTransactionManager> transactionManagerProvider,
                                 ObjectProvider<SagaMetricsPort> sagaMetricsProvider) {
        this(scheduledFlightRepository, flightsAcrossReplicas, fleet, sagaCompensationPort,
                sagaStatePortProvider != null ? sagaStatePortProvider.getIfAvailable() : null,
                slotReservationPortProvider != null ? slotReservationPortProvider.getIfAvailable() : null,
                transactionManagerProvider != null ? transactionManagerProvider.getIfAvailable() : null,
                sagaMetricsProvider != null ? sagaMetricsProvider.getIfAvailable() : null);
    }

    public ScheduleFlightUseCase(ScheduledFlightRepository scheduledFlightRepository,
                                 FlightsAcrossReplicas flightsAcrossReplicas,
                                 Fleet fleet,
                                 SagaCompensationPort sagaCompensationPort) {
        this(scheduledFlightRepository, flightsAcrossReplicas, fleet, sagaCompensationPort,
                (SagaStatePort) null, (SlotReservationPort) null, (PlatformTransactionManager) null, (SagaMetricsPort) null);
    }

    ScheduleFlightUseCase(ScheduledFlightRepository scheduledFlightRepository,
                          FlightsAcrossReplicas flightsAcrossReplicas,
                          Fleet fleet,
                          SagaCompensationPort sagaCompensationPort,
                          SagaStatePort sagaStatePort,
                          SlotReservationPort slotReservationPort) {
        this(scheduledFlightRepository, flightsAcrossReplicas, fleet, sagaCompensationPort,
                sagaStatePort, slotReservationPort, null, null);
    }

    ScheduleFlightUseCase(ScheduledFlightRepository scheduledFlightRepository,
                          FlightsAcrossReplicas flightsAcrossReplicas,
                          Fleet fleet,
                          SagaCompensationPort sagaCompensationPort,
                          SagaStatePort sagaStatePort,
                          SlotReservationPort slotReservationPort,
                          PlatformTransactionManager transactionManager,
                          SagaMetricsPort sagaMetrics) {
        this.scheduledFlightRepository = scheduledFlightRepository;
        this.flightsAcrossReplicas = flightsAcrossReplicas;
        this.fleet = fleet;
        this.sagaCompensationPort = sagaCompensationPort;
        this.sagaStatePort = sagaStatePort;
        this.slotReservationPort = slotReservationPort;
        this.sagaMetrics = sagaMetrics;
        if (transactionManager != null) {
            TransactionTemplate tx = new TransactionTemplate(transactionManager);
            tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            this.stepTx = tx;
        } else {
            this.stepTx = null;
        }
    }

    /**
     * Runs outside any enclosing transaction so each local step commits on its own: the PENDING
     * flight created in T1 is visible immediately while T2, T3 and C5 run over the broker, and a
     * failure in a later step compensates T1 with CANCELED rather than rolling it back silently.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public FlightResponse execute(ScheduleFlightRequest request) {
        return FlightResponse.from(executeDomain(request));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public FlightV3Response executeV3(ScheduleFlightRequest request) {
        ScheduledFlight scheduled = executeDomain(request);
        String reason = (sagaStatePort != null && scheduled.getId() != null)
                ? sagaStatePort.findLastErrorByFlightId(String.valueOf(scheduled.getId())).orElse(null)
                : null;
        return FlightV3Response.from(scheduled, reason);
    }

    private ScheduledFlight executeDomain(ScheduleFlightRequest request) {
        String sagaId = UUID.randomUUID().toString();
        try (MDC.MDCCloseable ignored = MDC.putCloseable("sagaId", sagaId)) {
            return runSaga(sagaId, request);
        }
    }

    private ScheduledFlight runSaga(String sagaId, ScheduleFlightRequest request) {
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

        // T1 (compensable): committed in its own transaction so PENDING is visible immediately.
        // Isolation countermeasures: per-aircraft lock + overlap check against both scheduled
        // flights and in-progress Sagas + semantic lock in PENDING state.
        ScheduledFlight saved;
        Object lock = aircraftLocks.computeIfAbsent(aircraftId, k -> new Object());
        synchronized (lock) {
            saved = inOwnTransaction(() -> {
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
                ScheduledFlight persisted = scheduledFlightRepository.save(scheduledFlight);
                if (sagaStatePort != null) {
                    sagaStatePort.startSaga(sagaId, String.valueOf(persisted.getId()), aircraftId, aircraft.model(),
                            origin, destination, persisted.getDepartureDateTime(), persisted.getArrivalDateTime());
                }
                if (sagaMetrics != null) {
                    sagaMetrics.recordStarted();
                }
                return persisted;
            });
        }

        long sagaStartNanos = System.nanoTime();
        String flightId = String.valueOf(saved.getId());
        boolean slotAttempted = false;

        // T2 (compensable): Airports & Routes — verify route, airport certifications and reserve departure slot.
        // Record intent BEFORE sending so a lost reply or crash triggers idempotent releaseSlot.
        if (slotReservationPort != null) {
            slotAttempted = true;
            if (sagaStatePort != null) {
                sagaStatePort.markSlotPending(sagaId);
            }
            try {
                SlotReservationResult slot = slotReservationPort.reserveSlot(
                        flightId, origin, destination, aircraft.model(), saved.getDepartureDateTime().toInstant());
                if (!slot.isReserved()) {
                    String reason = slot.detail() != null ? slot.detail() : "Slot reservation rejected: " + slot.reason();
                    if (sagaStatePort != null) {
                        sagaStatePort.markSlotRejected(sagaId, reason);
                    }
                    compensateT1(sagaId, saved, reason, sagaStartNanos, true, SagaStep.COMPENSATE_T1);
                    throw new RouteConflictException(reason);
                }
                if (sagaStatePort != null) {
                    sagaStatePort.markSlotReserved(sagaId, slot);
                }
            } catch (FleetUnavailableException e) {
                // Outcome is unknown (reply may have been lost after reserving): compensate idempotently.
                boolean t2Done = compensateT2(sagaId, flightId, true, e.getMessage());
                compensateT1(sagaId, saved, e.getMessage(), sagaStartNanos, t2Done, SagaStep.COMPENSATE_T2);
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

        // T3 (compensable): reserve aircraft instance in aircraft-maintenance (C4).
        // Record intent BEFORE sending so a lost reply or crash triggers idempotent cancellation.
        if (sagaStatePort != null) {
            sagaStatePort.markAircraftPending(sagaId);
        }
        try {
            fleet.sendFlightToAircraft(copy);
            if (sagaStatePort != null) {
                sagaStatePort.markAircraftReserved(sagaId);
            }
        } catch (FleetConflictException e) {
            if (sagaStatePort != null) {
                sagaStatePort.markAircraftRejected(sagaId, e.getMessage());
            }
            boolean t2Done = compensateT2(sagaId, flightId, slotAttempted, e.getMessage());
            compensateT1(sagaId, saved, e.getMessage(), sagaStartNanos, t2Done, SagaStep.COMPENSATE_T2);
            throw new AircraftUnavailableException(aircraftId);
        } catch (FleetUnavailableException e) {
            // Outcome is unknown (reply may have been lost after reserving): compensate T3, T2 and T1.
            boolean t3Done = compensateAircraftMaintenance(sagaId, saved, copy, e.getMessage());
            boolean t2Done = compensateT2(sagaId, flightId, slotAttempted, e.getMessage());
            SagaStep pending = !t2Done ? SagaStep.COMPENSATE_T2 : SagaStep.COMPENSATE_T3;
            compensateT1(sagaId, saved, e.getMessage(), sagaStartNanos, t3Done && t2Done, pending);
            throw e;
        }

        // Notify airports-routes with flight copy (C5, kept for Assignment 2 read model / popularity).
        try {
            fleet.sendFlightToRoutes(copy);
        } catch (FleetConflictException e) {
            boolean t3Done = compensateAircraftMaintenance(sagaId, saved, copy, e.getMessage());
            boolean t2Done = compensateT2(sagaId, flightId, slotAttempted, e.getMessage());
            SagaStep pending = !t2Done ? SagaStep.COMPENSATE_T2 : SagaStep.COMPENSATE_T3;
            compensateT1(sagaId, saved, e.getMessage(), sagaStartNanos, t3Done && t2Done, pending);
            throw new RouteConflictException("Route " + origin + " -> " + destination + " is unavailable or inactive.");
        } catch (FleetUnavailableException e) {
            boolean t3Done = compensateAircraftMaintenance(sagaId, saved, copy, e.getMessage());
            boolean t2Done = compensateT2(sagaId, flightId, slotAttempted, e.getMessage());
            SagaStep pending = !t2Done ? SagaStep.COMPENSATE_T2 : SagaStep.COMPENSATE_T3;
            compensateT1(sagaId, saved, e.getMessage(), sagaStartNanos, t3Done && t2Done, pending);
            throw e;
        }

        // T4 (retriable): mark flight operation SCHEDULED in its own transaction and complete Saga.
        ScheduledFlight scheduled = inOwnTransaction(() -> {
            saved.markScheduled();
            return scheduledFlightRepository.save(saved);
        });
        if (sagaStatePort != null) {
            sagaStatePort.markCompleted(sagaId);
        }
        if (sagaMetrics != null) {
            sagaMetrics.recordCompleted(Duration.ofNanos(System.nanoTime() - sagaStartNanos));
        }
        return scheduled;
    }

    private void compensateT1(String sagaId, ScheduledFlight saved, String reason, long sagaStartNanos,
                              boolean fullyCompensated, SagaStep pendingStep) {
        if (sagaStatePort != null) {
            sagaStatePort.markCompensating(sagaId, SagaStep.COMPENSATE_T1, reason);
        }
        inOwnTransaction(() -> {
            saved.cancel();
            return scheduledFlightRepository.save(saved);
        });
        if (fullyCompensated) {
            if (sagaStatePort != null) {
                sagaStatePort.markCompensated(sagaId, reason);
            }
            if (sagaMetrics != null) {
                sagaMetrics.recordCompensated(Duration.ofNanos(System.nanoTime() - sagaStartNanos));
            }
        } else {
            // Keep COMPENSATING so SagaRecoveryService retries the failed T2/T3 compensation.
            if (sagaStatePort != null) {
                sagaStatePort.markCompensating(sagaId, pendingStep, reason);
            }
            log.warn("SFO Saga {} canceled T1 but remains COMPENSATING at {} so recovery retries releasing external resources",
                    sagaId, pendingStep);
        }
    }

    private boolean compensateT2(String sagaId, String flightId, boolean slotAttempted, String reason) {
        if (!slotAttempted || slotReservationPort == null) {
            return true;
        }
        if (sagaStatePort != null) {
            sagaStatePort.markCompensating(sagaId, SagaStep.COMPENSATE_T2, reason);
        }
        try {
            slotReservationPort.releaseSlot(flightId);
            if (sagaStatePort != null) {
                sagaStatePort.markSlotReleased(sagaId);
            }
            return true;
        } catch (FleetUnavailableException | RestClientException e) {
            // Leave t2_slot_reserved=true and Saga COMPENSATING so SagaRecoveryService retries releaseSlot.
            log.warn("Could not release slot for flight {} immediately during compensation of Saga {}: {}",
                    flightId, sagaId, e.getMessage());
            return false;
        }
    }

    private boolean compensateAircraftMaintenance(String sagaId, ScheduledFlight saved, FlightCopy copy, String reason) {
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
            if (sagaStatePort != null) {
                sagaStatePort.markAircraftReleased(sagaId);
            }
            return true;
        } catch (FleetUnavailableException | RestClientException e) {
            sagaCompensationPort.recordFailedCompensation(canceledCopy, "AIRCRAFT", e.getMessage());
            return false;
        }
    }

    private <T> T inOwnTransaction(Supplier<T> action) {
        if (stepTx == null) {
            return action.get();
        }
        return stepTx.execute(status -> action.get());
    }
}
