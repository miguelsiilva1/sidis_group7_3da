package aisafe.flightops.infrastructure.saga;

import aisafe.fleet.application.Fleet;
import aisafe.fleet.domain.FlightCopy;
import aisafe.flights.application.SlotReservationPort;
import aisafe.flights.domain.SagaStatus;
import aisafe.flights.domain.SagaStep;
import aisafe.flights.domain.ScheduledFlightRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Recovers SFO Sagas left in {@code IN_PROGRESS} or {@code COMPENSATING} after a replica stopped
 * or restarted mid-execution, running the missing compensations in reverse order (T3, T2, T1).
 */
@Service
public class SagaRecoveryService {

    private static final Logger log = LoggerFactory.getLogger(SagaRecoveryService.class);
    private static final List<SagaStatus> RECOVERABLE = List.of(SagaStatus.IN_PROGRESS, SagaStatus.COMPENSATING);

    private final SagaInstanceRepository sagaRepository;
    private final ScheduledFlightRepository flightRepository;
    private final Fleet fleet;
    private final ObjectProvider<SlotReservationPort> slotReservationPort;
    private final long staleAfterSeconds;

    public SagaRecoveryService(SagaInstanceRepository sagaRepository,
                               ScheduledFlightRepository flightRepository,
                               Fleet fleet,
                               ObjectProvider<SlotReservationPort> slotReservationPort,
                               @Value("${aisafe.saga.recovery.stale-after-seconds:30}") long staleAfterSeconds) {
        this.sagaRepository = sagaRepository;
        this.flightRepository = flightRepository;
        this.fleet = fleet;
        this.slotReservationPort = slotReservationPort;
        this.staleAfterSeconds = staleAfterSeconds;
    }

    @Scheduled(fixedDelayString = "${aisafe.saga.recovery.interval-ms:10000}", initialDelay = 10000)
    @Transactional
    public void recoverStaleSagas() {
        OffsetDateTime threshold = OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(staleAfterSeconds);
        List<SagaInstance> stale = sagaRepository.findByStatusInAndUpdatedAtBefore(RECOVERABLE, threshold);
        for (SagaInstance saga : stale) {
            try (MDC.MDCCloseable ignored = MDC.putCloseable("sagaId", saga.getSagaId())) {
                compensate(saga);
            } catch (OptimisticLockingFailureException e) {
                log.info("SFO Saga {} is being recovered by another replica", saga.getSagaId());
            }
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
            Long flightVersion = 2L;
            Long parsedFlightId = null;
            if (saga.getFlightId() != null) {
                try {
                    parsedFlightId = Long.parseLong(saga.getFlightId());
                    flightVersion = flightRepository.findById(parsedFlightId)
                            .map(f -> (f.getVersion() != null ? f.getVersion() : 1L) + 1L)
                            .orElse(2L);
                } catch (NumberFormatException ignored) {
                    // Non-numeric flight id: fall back to default compensation version
                }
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
            }

            SlotReservationPort slots = slotReservationPort.getIfAvailable();
            if (saga.isT2SlotReserved() && saga.getFlightId() != null && slots != null) {
                saga.setCurrentStep(SagaStep.COMPENSATE_T2);
                slots.releaseSlot(saga.getFlightId());
                saga.setT2SlotReserved(false);
            }

            if (parsedFlightId != null) {
                saga.setCurrentStep(SagaStep.COMPENSATE_T1);
                flightRepository.findById(parsedFlightId).ifPresent(flight -> {
                    flight.cancel();
                    flightRepository.save(flight);
                });
            }

            saga.setStatus(SagaStatus.COMPENSATED);
            saga.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
            sagaRepository.save(saga);
            log.info("Recovered and compensated stale SFO Saga {} (flight {})", saga.getSagaId(), saga.getFlightId());
        } catch (Exception e) {
            saga.setLastError(truncate(e.getMessage()));
            saga.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
            sagaRepository.save(saga);
            log.warn("Recovery attempt {} failed for SFO Saga {}: {}",
                    saga.getRecoveryAttempts(), saga.getSagaId(), e.getMessage());
        }
    }

    private static String truncate(String error) {
        return (error != null && error.length() > 500) ? error.substring(0, 500) : error;
    }
}
