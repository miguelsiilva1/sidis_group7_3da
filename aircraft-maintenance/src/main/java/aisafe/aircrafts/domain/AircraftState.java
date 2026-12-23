package aisafe.aircrafts.domain;

import aisafe.aircrafts.domain.AircraftEvent.AircraftDetailsChanged;
import aisafe.aircrafts.domain.AircraftEvent.AircraftReleased;
import aisafe.aircrafts.domain.AircraftEvent.AircraftReservationRefused;
import aisafe.aircrafts.domain.AircraftEvent.AircraftReserved;
import aisafe.aircrafts.domain.AircraftEvent.AircraftRegistered;
import aisafe.aircrafts.domain.AircraftEvent.AircraftRemoved;
import aisafe.aircrafts.domain.AircraftEvent.AircraftStatusChanged;
import aisafe.aircrafts.domain.AircraftEvent.MaintenanceWindowCleared;
import aisafe.aircrafts.domain.AircraftEvent.MaintenanceWindowSet;
import aisafe.aircrafts.domain.AircraftEvent.ScheduleEvent;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The state of one aircraft, derived from its events: {@link #apply} gives the state after one
 * more event. The model is kept by name, as in the events.
 */
public record AircraftState(String registration, String modelName, LocalDate manufacturingDate,
                            AircraftStatus status, int seatCapacity, double range, List<String> features,
                            boolean removed, AircraftSchedule schedule) {

    public AircraftState {
        features = features == null ? List.of() : List.copyOf(features);
        schedule = schedule == null ? AircraftSchedule.EMPTY : schedule;
    }

    /**
     * The state after {@code event}.
     *
     * @param current the state before it, or null before the first event of the stream
     */
    public static AircraftState apply(AircraftState current, String registration, AircraftEvent event) {
        if (event instanceof AircraftRegistered e) {
            // Registered again after a removal: the decisions taken for its flights still hold
            return new AircraftState(registration, e.modelName(), e.manufacturingDate(), e.status(),
                    e.seatCapacity(), e.range(), e.features(), false, current == null ? null : current.schedule());
        }
        if (current == null) {
            throw new IllegalStateException("Stream " + registration + " does not start with AircraftRegistered");
        }
        return switch (event) {
            case AircraftDetailsChanged e -> new AircraftState(registration, e.modelName(), e.manufacturingDate(),
                    current.status(), e.seatCapacity(), e.range(), e.features(), current.removed(), current.schedule());
            case AircraftStatusChanged e -> new AircraftState(registration, current.modelName(),
                    current.manufacturingDate(), e.status(), current.seatCapacity(), current.range(),
                    current.features(), current.removed(), current.schedule());
            case AircraftRemoved e -> new AircraftState(registration, current.modelName(),
                    current.manufacturingDate(), current.status(), current.seatCapacity(), current.range(),
                    current.features(), true, current.schedule());
            case ScheduleEvent e -> current.withSchedule(scheduleAfter(current.schedule(), e));
            case AircraftRegistered e -> throw new IllegalStateException("unreachable");
        };
    }

    private static AircraftSchedule scheduleAfter(AircraftSchedule schedule, ScheduleEvent event) {
        return switch (event) {
            case AircraftReserved e -> schedule.withBooking(e.flightId(), new AircraftSchedule.Booking(
                    new AircraftSchedule.Window(e.departure(), e.arrival()), AircraftSchedule.Decision.RESERVED, null));
            case AircraftReservationRefused e -> schedule.withBooking(e.flightId(), new AircraftSchedule.Booking(
                    new AircraftSchedule.Window(e.departure(), e.arrival()), AircraftSchedule.Decision.REFUSED, e.reason()));
            case AircraftReleased e -> schedule.withBooking(e.flightId(), new AircraftSchedule.Booking(
                    schedule.booking(e.flightId()).map(AircraftSchedule.Booking::window).orElse(null),
                    AircraftSchedule.Decision.RELEASED, null));
            case MaintenanceWindowSet e -> schedule.withMaintenance(e.recordId(),
                    new AircraftSchedule.Window(e.start(), e.end()));
            case MaintenanceWindowCleared e -> schedule.withMaintenance(e.recordId(), null);
        };
    }

    private AircraftState withSchedule(AircraftSchedule changed) {
        return new AircraftState(registration, modelName, manufacturingDate, status, seatCapacity, range, features,
                removed, changed);
    }

    /** The first event of a new aircraft. */
    public static AircraftRegistered registered(Aircraft aircraft) {
        return new AircraftRegistered(aircraft.getModel().getModelName(), aircraft.getManufacturingDate(),
                aircraft.getStatus(), aircraft.getSeatCapacity(), aircraft.getRange(), aircraft.getFeatures());
    }

    /** The events that take this state to {@code updated}: none when nothing changed. */
    public List<AircraftEvent> changesTo(Aircraft updated) {
        List<AircraftEvent> events = new ArrayList<>();
        boolean detailsChanged = !modelName.equals(updated.getModel().getModelName())
                || !manufacturingDate.equals(updated.getManufacturingDate())
                || seatCapacity != updated.getSeatCapacity()
                || Double.compare(range, updated.getRange()) != 0
                || !features.equals(updated.getFeatures());
        if (detailsChanged) {
            events.add(new AircraftDetailsChanged(updated.getModel().getModelName(), updated.getManufacturingDate(),
                    updated.getSeatCapacity(), updated.getRange(), updated.getFeatures()));
        }
        if (status != updated.getStatus()) {
            events.add(new AircraftStatusChanged(updated.getStatus()));
        }
        return events;
    }

    /** The aircraft as the rest of the service knows it; {@code model} must be the one named here. */
    public Aircraft toAircraft(AircraftModel model) {
        if (!Objects.equals(model.getModelName(), modelName)) {
            throw new IllegalArgumentException("Model " + model.getModelName() + " is not " + modelName);
        }
        return new Aircraft(status, manufacturingDate, model, new RegistrationNumber(registration),
                seatCapacity, range, features);
    }
}
