package aisafe.slots.infrastructure.persistence.jpa;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

@Entity
@Table(name = "departure_slot",
        uniqueConstraints = @UniqueConstraint(name = "uk_departure_slot", columnNames = {"airport_code", "slot_hour", "slot_number"}))
public class DepartureSlotJpaEntity {

    @Id
    @Column(name = "flight_operation_id", length = 64)
    private String flightOperationId;

    @Column(name = "airport_code", length = 3, nullable = false)
    private String airportCode;

    @Column(name = "slot_hour", nullable = false)
    private Instant slotHour;

    @Column(name = "slot_number", nullable = false)
    private int slotNumber;

    protected DepartureSlotJpaEntity() {
    }

    public DepartureSlotJpaEntity(String flightOperationId, String airportCode, Instant slotHour, int slotNumber) {
        this.flightOperationId = flightOperationId;
        this.airportCode = airportCode;
        this.slotHour = slotHour;
        this.slotNumber = slotNumber;
    }

    public String getFlightOperationId() { return flightOperationId; }
    public String getAirportCode() { return airportCode; }
    public Instant getSlotHour() { return slotHour; }
    public int getSlotNumber() { return slotNumber; }
}
