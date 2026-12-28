package aisafe.aircrafts.domain;

import aisafe.aircrafts.domain.AircraftEvent.AircraftDetailsChanged;
import aisafe.aircrafts.domain.AircraftEvent.AircraftRegistered;
import aisafe.aircrafts.domain.AircraftEvent.AircraftRemoved;
import aisafe.aircrafts.domain.AircraftEvent.AircraftStatusChanged;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AircraftStateTest {

    private static final AircraftModel A320 = new AircraftModel("A320", Manufacturer.AIRBUS, 26730.0, 6150.0, 833.0, null, 180);
    private static final AircraftRegistered REGISTERED = new AircraftRegistered("A320", LocalDate.of(2020, 1, 1),
            AircraftStatus.AVAILABLE, 150, 5000.0, List.of("WiFi"));

    private static AircraftState replay(AircraftEvent... events) {
        AircraftState state = null;
        for (AircraftEvent event : events) {
            state = AircraftState.apply(state, "CS-TPA", event);
        }
        return state;
    }

    @Test
    void ensureStateIsTheResultOfItsEvents() {
        AircraftState state = replay(REGISTERED,
                new AircraftDetailsChanged("A320", LocalDate.of(2020, 1, 1), 160, 5500.0, List.of()),
                new AircraftStatusChanged(AircraftStatus.UNDER_MAINTENANCE));

        assertEquals(new AircraftState("CS-TPA", "A320", LocalDate.of(2020, 1, 1), AircraftStatus.UNDER_MAINTENANCE,
                160, 5500.0, List.of(), false, null), state);
    }

    @Test
    void ensureRemovedAircraftCanBeRegisteredAgain() {
        AircraftState removed = replay(REGISTERED, new AircraftRemoved());
        assertTrue(removed.removed());

        assertFalse(AircraftState.apply(removed, "CS-TPA", REGISTERED).removed());
    }

    @Test
    void ensureAStreamMustStartWithTheRegistration() {
        assertThrows(IllegalStateException.class,
                () -> AircraftState.apply(null, "CS-TPA", new AircraftStatusChanged(AircraftStatus.INACTIVE)));
    }

    @Test
    void ensureChangesAreOnlyWhatChanged() {
        AircraftState state = replay(REGISTERED);
        Aircraft aircraft = state.toAircraft(A320);

        assertEquals(List.of(), state.changesTo(aircraft));

        aircraft.changeStatus(AircraftStatus.INACTIVE);
        assertEquals(List.of(new AircraftStatusChanged(AircraftStatus.INACTIVE)), state.changesTo(aircraft));

        aircraft.updateDetails(null, null, 170, null, null, null);
        assertEquals(List.of(new AircraftDetailsChanged("A320", LocalDate.of(2020, 1, 1), 170, 5000.0, List.of("WiFi")),
                new AircraftStatusChanged(AircraftStatus.INACTIVE)), state.changesTo(aircraft));
    }

    @Test
    void ensureTheModelMustBeTheOneOfTheState() {
        AircraftModel other = new AircraftModel("B737", Manufacturer.BOEING, 26000.0, 6000.0, 830.0, null, 200);

        assertThrows(IllegalArgumentException.class, () -> replay(REGISTERED).toAircraft(other));
    }
}
