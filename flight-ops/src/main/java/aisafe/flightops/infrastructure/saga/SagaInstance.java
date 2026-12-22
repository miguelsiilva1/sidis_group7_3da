package aisafe.flightops.infrastructure.saga;

import aisafe.flights.domain.SagaStatus;
import aisafe.flights.domain.SagaStep;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.time.OffsetDateTime;

/**
 * Persistent record of one SFO Saga execution, allowing recovery after a replica restart.
 */
@Getter
@Setter
@NoArgsConstructor
public class SagaInstance {

    private String sagaId;
    private String flightId;
    private String aircraftRegistration;
    private String aircraftModel;
    private String originIataCode;
    private String destinationIataCode;
    private OffsetDateTime departureDateTime;
    private OffsetDateTime arrivalDateTime;
    private SagaStatus status;
    private SagaStep currentStep;
    private boolean t2SlotReserved;
    private boolean t3AircraftReserved;
    private String t2SlotAirport;
    private Instant t2SlotHour;
    private Integer t2SlotNumber;
    private int recoveryAttempts;
    private String lastError;
    /** Of the row this was read from; null while it is not stored yet (optimistic concurrency). */
    private Long version;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
