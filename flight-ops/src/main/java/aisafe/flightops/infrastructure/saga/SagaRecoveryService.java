package aisafe.flightops.infrastructure.saga;

import aisafe.fleet.application.Fleet;
import aisafe.fleet.domain.FleetConflictException;
import aisafe.fleet.domain.FlightCopy;
import aisafe.flights.application.SagaMetricsPort;
import aisafe.flights.application.SlotReservationPort;
import aisafe.flights.domain.FlightStatus;
import aisafe.flights.domain.SagaStatus;
import aisafe.flights.domain.SagaStep;
import aisafe.flights.domain.ScheduledFlight;
import aisafe.flights.domain.ScheduledFlightRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

/**
 * Recovers SFO Sagas left in {@code IN_PROGRESS} or {@code COMPENSATING} after a replica stopped
 * or restarted mid-execution:
 * <ul>
 *   <li>if T2 and T3 already succeeded ({@code IN_PROGRESS} at {@code T3_AIRCRAFT_RESERVED}), resumes forward (C5 + T4);</li>
 *   <li>otherwise (or if resuming C5 hits a conflict), compensates in reverse order (T3, T2, T1), saving after each step.</li>
 * </ul>
 */
@Service
public class SagaRecoveryService {

    private static final Logger log = LoggerFactory.getLogger(SagaRecoveryService.class);
    private static final List<SagaStatus> RECOVERABLE = List.of(SagaStatus.IN_PROGRESS, SagaStatus.COMPENSATING);

    private final SagaInstanceRepository sagaRepository;
    private final ScheduledFlightRepository flightRepository;
    private final Fleet fleet;
    private final ObjectProvider<SlotReservationPort> slotReservationPort;
    private final SagaMetricsPort sagaMetrics;
    private final TransactionTemplate stepTx;
    private final long staleAfterSeconds;

    @Autowired
    public SagaRecoveryService(SagaInstanceRepository sagaRepository,
                               ScheduledFlightRepository flightRepository,
                               Fleet fleet,
                               ObjectProvider<SlotReservationPort> slotReservationPort,
                               ObjectProvider<PlatformTransactionManager> transactionManagerProvider,
                               ObjectProvider<SagaMetricsPort> sagaMetricsProvider,
                               @Value("${aisafe.saga.recovery.stale-after-seconds:30}") long staleAfterSeconds) {
        this(sagaRepository, flightRepository, fleet, slotReservationPort, staleAfterSeconds,
                transactionManagerProvider != null ? transactionManagerProvider.getIfAvailable() : null,
                sagaMetricsProvider != null ? sagaMetricsProvider.getIfAvailable() : null);
    }

    SagaRecoveryService(SagaInstanceRepository sagaRepository,
                        ScheduledFlightRepository flightRepository,
                        Fleet fleet,
                        ObjectProvider<SlotReservationPort> slotReservationPort,
                        long staleAfterSeconds) {
        this(sagaRepository, flightRepository, fleet, slotReservationPort, staleAfterSeconds, null, null);
    }

    SagaRecoveryService(SagaInstanceRepository sagaRepository,
                        ScheduledFlightRepository flightRepository,
                        Fleet fleet,
                        ObjectProvider<SlotReservationPort> slotReservationPort,
                        long staleAfterSeconds,
                        PlatformTransactionManager transactionManager,
                        SagaMetricsPort sagaMetrics) {
        this.sagaRepository = sagaRepository;
        this.flightRepository = flightRepository;
        this.fleet = fleet;
        this.slotReservationPort = slotReservationPort;
        this.sagaMetrics = sagaMetrics;
        this.staleAfterSeconds = staleAfterSeconds;
        if (transactionManager != null) {
            TransactionTemplate tx = new TransactionTemplate(transactionManager);
            tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            this.stepTx = tx;
        } else {
            this.stepTx = null;
        }
    }

    @Scheduled(fixedDelayString = "${aisafe.saga.recovery.interval-ms:10000}", initialDelay = 10000)
    public void recoverStaleSagas() {
        OffsetDateTime threshold = OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(staleAfterSeconds);
        List<SagaInstance> stale = sagaRepository.findByStatusInAndUpdatedAtBefore(RECOVERABLE, threshold);
        for (SagaInstance saga : stale) {
            try (MDC.MDCCloseable ignored = MDC.putCloseable("sagaId", saga.getSagaId())) {
                recover(saga);
            } catch (OptimisticLockingFailureException e) {
                log.info("SFO Saga {} is being recovered by another replica", saga.getSagaId());
            }
        }
    }

    void recover(SagaInstance saga) {
        Long flightId = parseFlightId(saga.getFlightId());
        if (flightId != null) {
            Optional<ScheduledFlight> flight = flightRepository.findById(flightId);
            if (flight.isEmpty()) {
                // Another replica owns the flight and has not replicated it here yet.
                // Do NOT compensate T3/T2 from a replica that cannot even see T1: let the
                // owning replica (or a later cycle after replication) resume or compensate it.
                log.warn("Skipping recovery of SFO Saga {} on this replica because flight {} is not stored locally yet",
                        saga.getSagaId(), saga.getFlightId());
                return;
            }
            if (saga.getStatus() == SagaStatus.IN_PROGRESS && flight.get().getStatus() == FlightStatus.SCHEDULED) {
                saga.setStatus(SagaStatus.COMPLETED);
                saga.setCurrentStep(SagaStep.T4_SCHEDULED);
                saga.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
                sagaRepository.save(saga);
                if (sagaMetrics != null && saga.getCreatedAt() != null) {
                    sagaMetrics.recordCompleted(Duration.between(saga.getCreatedAt(), saga.getUpdatedAt()));
                }
                log.info("Recovered stale SFO Saga {} as COMPLETED (flight {} already SCHEDULED)",
                        saga.getSagaId(), saga.getFlightId());
                return;
            }
        }
        if (canResume(saga)) {
            resume(saga);
        } else {
            compensate(saga);
        }
    }

    private boolean canResume(SagaInstance saga) {
        if (saga.getStatus() != SagaStatus.IN_PROGRESS || saga.getCurrentStep() != SagaStep.T3_AIRCRAFT_RESERVED) {
            return false;
        }
        Long flightId = parseFlightId(saga.getFlightId());
        if (flightId == null) {
            return false;
        }
        Optional<ScheduledFlight> flight = flightRepository.findById(flightId);
        return flight.isPresent() && flight.get().getStatus() == FlightStatus.PENDING;
    }

    void resume(SagaInstance saga) {
        log.info("Resuming stale SFO Saga {} forward from step {} (flight {})",
                saga.getSagaId(), saga.getCurrentStep(), saga.getFlightId());
        saga.setRecoveryAttempts(saga.getRecoveryAttempts() + 1);
        saga.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
        // Optimistic claim so only one replica resumes this Saga
        sagaRepository.save(saga);

        Long parsedFlightId = parseFlightId(saga.getFlightId());
        ScheduledFlight flight = flightRepository.findById(parsedFlightId).orElse(null);
        if (flight == null || flight.getStatus() != FlightStatus.PENDING) {
            compensate(saga);
            return;
        }

        FlightCopy copy = new FlightCopy(
                saga.getFlightId(),
                saga.getDepartureDateTime(),
                saga.getArrivalDateTime(),
                "SCHEDULED",
                saga.getOriginIataCode(),
                saga.getDestinationIataCode(),
                saga.getAircraftRegistration(),
                flight.getVersion() != null ? flight.getVersion() : 1L
        );

        try {
            fleet.sendFlightToRoutes(copy);
            inOwnTransaction(() -> {
                flight.markScheduled();
                flightRepository.save(flight);
            });
            saga.setStatus(SagaStatus.COMPLETED);
            saga.setCurrentStep(SagaStep.T4_SCHEDULED);
            saga.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
            sagaRepository.save(saga);
            if (sagaMetrics != null && saga.getCreatedAt() != null) {
                sagaMetrics.recordCompleted(Duration.between(saga.getCreatedAt(), saga.getUpdatedAt()));
            }
            log.info("Resumed and completed SFO Saga {} (flight {})", saga.getSagaId(), saga.getFlightId());
        } catch (FleetConflictException e) {
            log.warn("Resuming SFO Saga {} hit route conflict ({}), switching to compensation",
                    saga.getSagaId(), e.getMessage());
            saga.setLastError(truncate(e.getMessage()));
            compensate(saga);
        } catch (Exception e) {
            saga.setLastError(truncate(e.getMessage()));
            saga.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
            sagaRepository.save(saga);
            log.warn("Resume attempt {} failed for SFO Saga {}: {}",
                    saga.getRecoveryAttempts(), saga.getSagaId(), e.getMessage());
        }
    }

    void compensate(SagaInstance saga) {
        log.warn("Recovering stale SFO Saga {} at step {} (flight {})",
                saga.getSagaId(), saga.getCurrentStep(), saga.getFlightId());
        saga.setStatus(SagaStatus.COMPENSATING);
        saga.setRecoveryAttempts(saga.getRecoveryAttempts() + 1);
        // Every replica looks for stale Sagas: the one whose save goes through compensates this one
        saga.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
        sagaRepository.save(saga);

        try {
            Long parsedFlightId = parseFlightId(saga.getFlightId());
            Long flightVersion = 2L;
            if (parsedFlightId != null) {
                flightVersion = flightRepository.findById(parsedFlightId)
                        .map(f -> (f.getVersion() != null ? f.getVersion() : 1L) + 1L)
                        .orElse(2L);
            }

            if (saga.isT3AircraftReserved() && saga.getFlightId() != null) {
                saga.setCurrentStep(SagaStep.COMPENSATE_T3);
                FlightCopy canceledCopy = new FlightCopy(
                        saga.getFlightId(),
                        saga.getDepartureDateTime(),
                        saga.getArrivalDateTime(),
                        "CANCELED",
                        saga.getOriginIataCode(),
                        saga.getDestinationIataCode(),
                        saga.getAircraftRegistration(),
                        flightVersion
                );
                fleet.sendFlightToAircraft(canceledCopy);
                saga.setT3AircraftReserved(false);
                saga.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
                sagaRepository.save(saga);
            }

            SlotReservationPort slots = slotReservationPort.getIfAvailable();
            if (saga.isT2SlotReserved() && saga.getFlightId() != null && slots != null) {
                saga.setCurrentStep(SagaStep.COMPENSATE_T2);
                slots.releaseSlot(saga.getFlightId());
                saga.setT2SlotReserved(false);
                saga.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
                sagaRepository.save(saga);
            }

            if (parsedFlightId != null) {
                saga.setCurrentStep(SagaStep.COMPENSATE_T1);
                boolean t1Found = inOwnTransaction(() -> {
                    Optional<ScheduledFlight> opt = flightRepository.findById(parsedFlightId);
                    if (opt.isEmpty()) {
                        return false;
                    }
                    ScheduledFlight flight = opt.get();
                    if (flight.getStatus() != FlightStatus.CANCELED) {
                        flight.cancel();
                        flightRepository.save(flight);
                    }
                    return true;
                });
                if (!t1Found) {
                    // Another replica may hold the PENDING flight before replication reaches this one.
                    // Never mark COMPENSATED while T1 has not actually been canceled.
                    saga.setLastError("Flight " + parsedFlightId + " not present on this replica; keeping Saga COMPENSATING");
                    saga.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
                    sagaRepository.save(saga);
                    log.warn("SFO Saga {} cannot cancel T1 on this replica because flight {} is not stored locally yet; leaving COMPENSATING",
                            saga.getSagaId(), parsedFlightId);
                    return;
                }
            }

            saga.setStatus(SagaStatus.COMPENSATED);
            saga.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
            sagaRepository.save(saga);
            if (sagaMetrics != null && saga.getCreatedAt() != null) {
                sagaMetrics.recordCompensated(Duration.between(saga.getCreatedAt(), saga.getUpdatedAt()));
            }
            log.info("Recovered and compensated stale SFO Saga {} (flight {})", saga.getSagaId(), saga.getFlightId());
        } catch (Exception e) {
            saga.setLastError(truncate(e.getMessage()));
            saga.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
            sagaRepository.save(saga);
            log.warn("Recovery attempt {} failed for SFO Saga {}: {}",
                    saga.getRecoveryAttempts(), saga.getSagaId(), e.getMessage());
        }
    }

    private void inOwnTransaction(Runnable action) {
        if (stepTx == null) {
            action.run();
            return;
        }
        stepTx.executeWithoutResult(status -> action.run());
    }

    private <T> T inOwnTransaction(java.util.function.Supplier<T> action) {
        if (stepTx == null) {
            return action.get();
        }
        return stepTx.execute(status -> action.get());
    }

    private static Long parseFlightId(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String truncate(String error) {
        return (error != null && error.length() > 500) ? error.substring(0, 500) : error;
    }
}
