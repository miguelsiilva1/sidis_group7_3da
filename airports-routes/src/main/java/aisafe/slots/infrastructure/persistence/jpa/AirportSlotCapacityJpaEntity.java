package aisafe.slots.infrastructure.persistence.jpa;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "airport_slot_capacity")
public class AirportSlotCapacityJpaEntity {

    @Id
    @Column(name = "airport_code", length = 3)
    private String airportCode;

    @Column(name = "slots_per_hour", nullable = false)
    private int slotsPerHour;

    protected AirportSlotCapacityJpaEntity() {
    }

    public AirportSlotCapacityJpaEntity(String airportCode, int slotsPerHour) {
        this.airportCode = airportCode;
        this.slotsPerHour = slotsPerHour;
    }

    public String getAirportCode() { return airportCode; }
    public int getSlotsPerHour() { return slotsPerHour; }
}
