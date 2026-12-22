package aisafe.flightops.infrastructure.saga;

import aisafe.flights.domain.SagaStatus;
import aisafe.flights.domain.SagaStep;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.time.OffsetDateTime;

/**
 * Persistent record of one SFO Saga execution, allowing recovery after a replica restart.
 */
@Entity
@Table(name = "saga_instance")
@Getter
@Setter
@NoArgsConstructor
public class SagaInstanceJpaEntity {

    @Id
    @Column(name = "saga_id", length = 64, nullable = false)
    private String sagaId;

    @Column(name = "flight_id", length = 64)
    private String flightId;

    @Column(name = "aircraft_registration", length = 32, nullable = false)
    private String aircraftRegistration;

    @Column(name = "aircraft_model", length = 100)
    private String aircraftModel;

    @Column(name = "origin_iata_code", length = 3, nullable = false)
    private String originIataCode;

    @Column(name = "destination_iata_code", length = 3, nullable = false)
    private String destinationIataCode;

    @Column(name = "departure_date_time", nullable = false)
    private OffsetDateTime departureDateTime;

    @Column(name = "arrival_date_time", nullable = false)
    private OffsetDateTime arrivalDateTime;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 32, nullable = false)
    private SagaStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "current_step", length = 32, nullable = false)
    private SagaStep currentStep;

    @Column(name = "t2_slot_reserved", nullable = false)
    private boolean t2SlotReserved;

    @Column(name = "t3_aircraft_reserved", nullable = false)
    private boolean t3AircraftReserved;

    @Column(name = "t2_slot_airport", length = 3)
    private String t2SlotAirport;

    @Column(name = "t2_slot_hour")
    private Instant t2SlotHour;

    @Column(name = "t2_slot_number")
    private Integer t2SlotNumber;

    @Column(name = "recovery_attempts", nullable = false)
    private int recoveryAttempts;

    @Column(name = "last_error", length = 500)
    private String lastError;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;
}
