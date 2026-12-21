package aisafe.flightops.infrastructure.saga;

import aisafe.flights.application.SagaStatePort;
import aisafe.flights.application.SlotReservationPort.SlotReservationResult;
import aisafe.flights.domain.SagaStatus;
import aisafe.flights.domain.SagaStep;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Persists SFO Saga state in its own transaction ({@code REQUIRES_NEW}) so progress is committed
 * immediately after each step and survives a failure or rollback in later steps.
 */
@Service
public class SagaStateService implements SagaStatePort {

    private static final List<SagaStatus> ACTIVE_STATUSES = List.of(SagaStatus.IN_PROGRESS, SagaStatus.COMPENSATING);

    private final SagaInstanceRepository repository;

    public SagaStateService(SagaInstanceRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasOverlappingInProgressSaga(String aircraftRegistration, OffsetDateTime departure, OffsetDateTime arrival) {
        return repository.findByAircraftRegistrationAndStatusIn(aircraftRegistration, ACTIVE_STATUSES).stream()
                .anyMatch(s -> s.getDepartureDateTime().isBefore(arrival) && s.getArrivalDateTime().isAfter(departure));
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void startSaga(String sagaId, String flightId, String aircraftRegistration, String aircraftModel,
                          String origin, String destination, OffsetDateTime departure, OffsetDateTime arrival) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        SagaInstanceJpaEntity entity = new SagaInstanceJpaEntity();
        entity.setSagaId(sagaId);
        entity.setFlightId(flightId);
        entity.setAircraftRegistration(aircraftRegistration);
        entity.setAircraftModel(aircraftModel);
        entity.setOriginIataCode(origin);
        entity.setDestinationIataCode(destination);
        entity.setDepartureDateTime(departure);
        entity.setArrivalDateTime(arrival);
        entity.setStatus(SagaStatus.IN_PROGRESS);
        entity.setCurrentStep(SagaStep.T1_PENDING);
        entity.setT2SlotReserved(false);
        entity.setT3AircraftReserved(false);
        entity.setRecoveryAttempts(0);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        repository.save(entity);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markSlotReserved(String sagaId, SlotReservationResult slot) {
        repository.findById(sagaId).ifPresent(entity -> {
            entity.setT2SlotReserved(true);
            entity.setT2SlotAirport(slot.airport());
            entity.setT2SlotHour(slot.hour());
            entity.setT2SlotNumber(slot.slotNumber());
            entity.setCurrentStep(SagaStep.T2_SLOT_RESERVED);
            entity.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
            repository.save(entity);
        });
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markAircraftReserved(String sagaId) {
        repository.findById(sagaId).ifPresent(entity -> {
            entity.setT3AircraftReserved(true);
            entity.setCurrentStep(SagaStep.T3_AIRCRAFT_RESERVED);
            entity.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
            repository.save(entity);
        });
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markCompleted(String sagaId) {
        repository.findById(sagaId).ifPresent(entity -> {
            entity.setStatus(SagaStatus.COMPLETED);
            entity.setCurrentStep(SagaStep.T4_SCHEDULED);
            entity.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
            repository.save(entity);
        });
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markCompensating(String sagaId, SagaStep step, String reason) {
        repository.findById(sagaId).ifPresent(entity -> {
            entity.setStatus(SagaStatus.COMPENSATING);
            entity.setCurrentStep(step);
            entity.setLastError(truncate(reason));
            entity.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
            repository.save(entity);
        });
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markCompensated(String sagaId, String reason) {
        repository.findById(sagaId).ifPresent(entity -> {
            entity.setStatus(SagaStatus.COMPENSATED);
            entity.setCurrentStep(SagaStep.COMPENSATE_T1);
            entity.setLastError(truncate(reason));
            entity.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
            repository.save(entity);
        });
    }

    private static String truncate(String error) {
        return (error != null && error.length() > 500) ? error.substring(0, 500) : error;
    }
}
