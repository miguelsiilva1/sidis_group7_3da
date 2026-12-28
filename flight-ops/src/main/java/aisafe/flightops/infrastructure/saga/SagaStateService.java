package aisafe.flightops.infrastructure.saga;

import aisafe.flights.application.SagaStatePort;
import aisafe.flights.application.SlotReservationPort.SlotReservationResult;
import aisafe.flights.domain.SagaStatus;
import aisafe.flights.domain.SagaStep;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Persists SFO Saga state in the database shared by the replicas, outside the transaction of the use
 * case, so progress is committed immediately after each step and survives a failure in later steps.
 */
@Service
public class SagaStateService implements SagaStatePort {

    private static final List<SagaStatus> ACTIVE_STATUSES = List.of(SagaStatus.IN_PROGRESS, SagaStatus.COMPENSATING);

    private final SagaInstanceRepository repository;

    public SagaStateService(SagaInstanceRepository repository) {
        this.repository = repository;
    }

    @Override
    public boolean hasOverlappingInProgressSaga(String aircraftRegistration, OffsetDateTime departure, OffsetDateTime arrival) {
        return repository.findByAircraftRegistrationAndStatusIn(aircraftRegistration, ACTIVE_STATUSES).stream()
                .anyMatch(s -> s.getDepartureDateTime().isBefore(arrival) && s.getArrivalDateTime().isAfter(departure));
    }

    @Override
    public void startSaga(String sagaId, String flightId, String aircraftRegistration, String aircraftModel,
                          String origin, String destination, OffsetDateTime departure, OffsetDateTime arrival) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        SagaInstance entity = new SagaInstance();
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
    public void markSlotPending(String sagaId) {
        repository.findById(sagaId).ifPresent(entity -> {
            entity.setT2SlotReserved(true);
            entity.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
            repository.save(entity);
        });
    }

    @Override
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
    public void markSlotRejected(String sagaId, String reason) {
        repository.findById(sagaId).ifPresent(entity -> {
            entity.setT2SlotReserved(false);
            entity.setLastError(truncate(reason));
            entity.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
            repository.save(entity);
        });
    }

    @Override
    public void markSlotReleased(String sagaId) {
        repository.findById(sagaId).ifPresent(entity -> {
            entity.setT2SlotReserved(false);
            entity.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
            repository.save(entity);
        });
    }

    @Override
    public void markAircraftPending(String sagaId) {
        repository.findById(sagaId).ifPresent(entity -> {
            entity.setT3AircraftReserved(true);
            entity.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
            repository.save(entity);
        });
    }

    @Override
    public void markAircraftReserved(String sagaId) {
        repository.findById(sagaId).ifPresent(entity -> {
            entity.setT3AircraftReserved(true);
            entity.setCurrentStep(SagaStep.T3_AIRCRAFT_RESERVED);
            entity.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
            repository.save(entity);
        });
    }

    @Override
    public void markAircraftRejected(String sagaId, String reason) {
        repository.findById(sagaId).ifPresent(entity -> {
            entity.setT3AircraftReserved(false);
            entity.setLastError(truncate(reason));
            entity.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
            repository.save(entity);
        });
    }

    @Override
    public void markAircraftReleased(String sagaId) {
        repository.findById(sagaId).ifPresent(entity -> {
            entity.setT3AircraftReserved(false);
            entity.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
            repository.save(entity);
        });
    }

    @Override
    public void markCompleted(String sagaId) {
        repository.findById(sagaId).ifPresent(entity -> {
            entity.setStatus(SagaStatus.COMPLETED);
            entity.setCurrentStep(SagaStep.T4_SCHEDULED);
            entity.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
            repository.save(entity);
        });
    }

    @Override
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
    public void markCompensated(String sagaId, String reason) {
        repository.findById(sagaId).ifPresent(entity -> {
            entity.setStatus(SagaStatus.COMPENSATED);
            entity.setCurrentStep(SagaStep.COMPENSATE_T1);
            entity.setLastError(truncate(reason));
            entity.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
            repository.save(entity);
        });
    }

    @Override
    public Optional<String> findLastErrorByFlightId(String flightId) {
        return repository.findLatestByFlightId(flightId)
                .map(SagaInstance::getLastError)
                .filter(error -> error != null && !error.isBlank());
    }

    @Override
    public Map<String, String> findLastErrorsByFlightIds(Collection<String> flightIds) {
        if (flightIds == null || flightIds.isEmpty()) {
            return Map.of();
        }
        Map<String, String> errors = new HashMap<>();
        // Query is ordered by updated_at DESC, so the first non-blank error per flight wins.
        for (SagaInstance saga : repository.findLatestByFlightIds(flightIds)) {
            String error = saga.getLastError();
            if (saga.getFlightId() != null && error != null && !error.isBlank()) {
                errors.putIfAbsent(saga.getFlightId(), error);
            }
        }
        return errors;
    }

    private static String truncate(String error) {
        return (error != null && error.length() > 500) ? error.substring(0, 500) : error;
    }
}
