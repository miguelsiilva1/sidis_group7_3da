package aisafe.flightops.infrastructure.saga;

import aisafe.flights.domain.SagaStatus;
import aisafe.flights.domain.SagaStep;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * The Saga instances in the database shared by the replicas. Each save commits on its own, so the
 * progress of a Saga survives a failure of the steps after it.
 */
@Repository
public class SagaInstanceRepository {

    private static final String INSERT = """
            INSERT INTO saga_instance (saga_id, version,
            flight_id, aircraft_registration, aircraft_model, origin_iata_code,
            destination_iata_code, departure_date_time, arrival_date_time, status,
            current_step, t2_slot_reserved, t3_aircraft_reserved, t2_slot_airport,
            t2_slot_hour, t2_slot_number, recovery_attempts, last_error,
            created_at, updated_at)
            VALUES (:sagaId, 0,
            :flightId, :aircraftRegistration, :aircraftModel, :originIataCode,
            :destinationIataCode, :departureDateTime, :arrivalDateTime, :status,
            :currentStep, :t2SlotReserved, :t3AircraftReserved, :t2SlotAirport,
            :t2SlotHour, :t2SlotNumber, :recoveryAttempts, :lastError,
            :createdAt, :updatedAt)""";

    private static final String UPDATE = """
            UPDATE saga_instance SET version = version + 1,
            flight_id = :flightId, aircraft_registration = :aircraftRegistration, aircraft_model = :aircraftModel,
            origin_iata_code = :originIataCode, destination_iata_code = :destinationIataCode, departure_date_time = :departureDateTime,
            arrival_date_time = :arrivalDateTime, status = :status, current_step = :currentStep,
            t2_slot_reserved = :t2SlotReserved, t3_aircraft_reserved = :t3AircraftReserved, t2_slot_airport = :t2SlotAirport,
            t2_slot_hour = :t2SlotHour, t2_slot_number = :t2SlotNumber, recovery_attempts = :recoveryAttempts,
            last_error = :lastError, created_at = :createdAt, updated_at = :updatedAt
            WHERE saga_id = :sagaId AND version = :version""";

    private final SagaDatabase database;

    public SagaInstanceRepository(SagaDatabase database) {
        this.database = database;
    }

    /**
     * Stores a new Saga, or the changes to one read before.
     *
     * @throws OptimisticLockingFailureException if another replica changed it since it was read
     */
    public void save(SagaInstance saga) {
        boolean isNew = saga.getVersion() == null;
        var statement = database.jdbc().sql(isNew ? INSERT : UPDATE)
                .param("sagaId", saga.getSagaId())
                .param("flightId", saga.getFlightId())
                .param("aircraftRegistration", saga.getAircraftRegistration())
                .param("aircraftModel", saga.getAircraftModel())
                .param("originIataCode", saga.getOriginIataCode())
                .param("destinationIataCode", saga.getDestinationIataCode())
                .param("departureDateTime", saga.getDepartureDateTime())
                .param("arrivalDateTime", saga.getArrivalDateTime())
                .param("status", saga.getStatus().name())
                .param("currentStep", saga.getCurrentStep().name())
                .param("t2SlotReserved", saga.isT2SlotReserved())
                .param("t3AircraftReserved", saga.isT3AircraftReserved())
                .param("t2SlotAirport", saga.getT2SlotAirport())
                .param("t2SlotHour", saga.getT2SlotHour() == null ? null : saga.getT2SlotHour().atOffset(ZoneOffset.UTC))
                .param("t2SlotNumber", saga.getT2SlotNumber())
                .param("recoveryAttempts", saga.getRecoveryAttempts())
                .param("lastError", saga.getLastError())
                .param("createdAt", saga.getCreatedAt())
                .param("updatedAt", saga.getUpdatedAt());
        if (isNew) {
            statement.update();
            saga.setVersion(0L);
            return;
        }
        if (statement.param("version", saga.getVersion()).update() == 0) {
            throw new OptimisticLockingFailureException("Saga " + saga.getSagaId() + " was changed by another replica");
        }
        saga.setVersion(saga.getVersion() + 1);
    }

    public Optional<SagaInstance> findById(String sagaId) {
        return database.jdbc().sql("SELECT * FROM saga_instance WHERE saga_id = ?")
                .param(sagaId)
                .query(SagaInstanceRepository::read).optional();
    }

    public List<SagaInstance> findByStatusInAndUpdatedAtBefore(Collection<SagaStatus> statuses, OffsetDateTime threshold) {
        return database.jdbc().sql("SELECT * FROM saga_instance WHERE status IN (:statuses) AND updated_at < :threshold")
                .param("statuses", names(statuses))
                .param("threshold", threshold)
                .query(SagaInstanceRepository::read).list();
    }

    public List<SagaInstance> findByAircraftRegistrationAndStatusIn(String aircraftRegistration, Collection<SagaStatus> statuses) {
        return database.jdbc().sql("SELECT * FROM saga_instance WHERE aircraft_registration = :aircraft AND status IN (:statuses)")
                .param("aircraft", aircraftRegistration)
                .param("statuses", names(statuses))
                .query(SagaInstanceRepository::read).list();
    }

    public Optional<SagaInstance> findLatestByFlightId(String flightId) {
        return database.jdbc().sql("SELECT * FROM saga_instance WHERE flight_id = :flightId ORDER BY updated_at DESC")
                .param("flightId", flightId)
                .query(SagaInstanceRepository::read).list().stream().findFirst();
    }

    public List<SagaInstance> findLatestByFlightIds(Collection<String> flightIds) {
        if (flightIds == null || flightIds.isEmpty()) {
            return List.of();
        }
        return database.jdbc().sql("SELECT * FROM saga_instance WHERE flight_id IN (:flightIds) ORDER BY updated_at DESC")
                .param("flightIds", flightIds)
                .query(SagaInstanceRepository::read).list();
    }

    private static List<String> names(Collection<SagaStatus> statuses) {
        return statuses.stream().map(Enum::name).toList();
    }

    private static SagaInstance read(ResultSet row, int number) throws SQLException {
        SagaInstance saga = new SagaInstance();
        saga.setSagaId(row.getString("saga_id"));
        saga.setVersion(row.getLong("version"));
        saga.setFlightId(row.getString("flight_id"));
        saga.setAircraftRegistration(row.getString("aircraft_registration"));
        saga.setAircraftModel(row.getString("aircraft_model"));
        saga.setOriginIataCode(row.getString("origin_iata_code"));
        saga.setDestinationIataCode(row.getString("destination_iata_code"));
        saga.setDepartureDateTime(row.getObject("departure_date_time", OffsetDateTime.class));
        saga.setArrivalDateTime(row.getObject("arrival_date_time", OffsetDateTime.class));
        saga.setStatus(SagaStatus.valueOf(row.getString("status")));
        saga.setCurrentStep(SagaStep.valueOf(row.getString("current_step")));
        saga.setT2SlotReserved(row.getBoolean("t2_slot_reserved"));
        saga.setT3AircraftReserved(row.getBoolean("t3_aircraft_reserved"));
        saga.setT2SlotAirport(row.getString("t2_slot_airport"));
        OffsetDateTime slotHour = row.getObject("t2_slot_hour", OffsetDateTime.class);
        saga.setT2SlotHour(slotHour == null ? null : slotHour.toInstant());
        saga.setT2SlotNumber(row.getObject("t2_slot_number", Integer.class));
        saga.setRecoveryAttempts(row.getInt("recovery_attempts"));
        saga.setLastError(row.getString("last_error"));
        saga.setCreatedAt(row.getObject("created_at", OffsetDateTime.class));
        saga.setUpdatedAt(row.getObject("updated_at", OffsetDateTime.class));
        return saga;
    }
}
