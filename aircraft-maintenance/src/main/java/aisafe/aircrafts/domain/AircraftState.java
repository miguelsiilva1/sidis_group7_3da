package aisafe.aircrafts.domain;

import aisafe.aircrafts.domain.AircraftEvent.AircraftDetailsChanged;
import aisafe.aircrafts.domain.AircraftEvent.AircraftRegistered;
import aisafe.aircrafts.domain.AircraftEvent.AircraftRemoved;
import aisafe.aircrafts.domain.AircraftEvent.AircraftStatusChanged;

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
                            boolean removed) {

    public AircraftState {
        features = features == null ? List.of() : List.copyOf(features);
    }

    /**
     * The state after {@code event}.
     *
     * @param current the state before it, or null before the first event of the stream
     */
    public static AircraftState apply(AircraftState current, String registration, AircraftEvent event) {
        if (event instanceof AircraftRegistered e) {
            return new AircraftState(registration, e.modelName(), e.manufacturingDate(), e.status(),
                    e.seatCapacity(), e.range(), e.features(), false);
        }
        if (current == null) {
            throw new IllegalStateException("Stream " + registration + " does not start with AircraftRegistered");
        }
        return switch (event) {
            case AircraftDetailsChanged e -> new AircraftState(registration, e.modelName(), e.manufacturingDate(),
                    current.status(), e.seatCapacity(), e.range(), e.features(), current.removed());
            case AircraftStatusChanged e -> new AircraftState(registration, current.modelName(),
                    current.manufacturingDate(), e.status(), current.seatCapacity(), current.range(),
                    current.features(), current.removed());
            case AircraftRemoved e -> new AircraftState(registration, current.modelName(),
                    current.manufacturingDate(), current.status(), current.seatCapacity(), current.range(),
                    current.features(), true);
            case AircraftRegistered e -> throw new IllegalStateException("unreachable");
        };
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
