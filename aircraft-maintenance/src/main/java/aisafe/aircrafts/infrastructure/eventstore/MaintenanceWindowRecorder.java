package aisafe.aircrafts.infrastructure.eventstore;

import aisafe.aircrafts.domain.AircraftEvent;
import aisafe.aircrafts.domain.AircraftEvent.MaintenanceWindowCleared;
import aisafe.aircrafts.domain.AircraftEvent.MaintenanceWindowSet;
import aisafe.aircrafts.domain.AircraftEventStore;
import aisafe.aircrafts.domain.AircraftSchedule;
import aisafe.aircrafts.domain.AircraftStream;
import aisafe.aircrafts.domain.RegistrationNumber;
import aisafe.shared.domain.ConcurrencyException;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;

/**
 * Keeps the planned maintenance of each aircraft in its event stream, so that step T3 decides a
 * reservation and a maintenance window on the same stream, with the same version check: a
 * maintenance planned while a flight asks for the aircraft is never missed by both.
 *
 * <p>A record is planned while it is {@code PLANNED} or {@code IN_PROGRESS}, from its start date
 * (UTC) for its expected duration (minutes). Called by the replica that made the change, not by
 * the ones that receive its copy; writes nothing when the stream already shows that window.</p>
 */
@Component
public class MaintenanceWindowRecorder {

    /**
     * Each refused append means another change of the aircraft was stored: with this many changes
     * at once, every one of them is decided (and the rest answered 412, which compensates).
     */
    private static final int ATTEMPTS = 10;

    private final AircraftEventStore eventStore;

    public MaintenanceWindowRecorder(AircraftEventStore eventStore) {
        this.eventStore = eventStore;
    }

    /**
     * @param planned whether the record is planned or in progress
     * @param minutes its expected duration
     */
    public void changed(String recordId, RegistrationNumber registration, boolean planned,
                        LocalDateTime start, int minutes) {
        AircraftSchedule.Window window = planned
                ? new AircraftSchedule.Window(start.toInstant(ZoneOffset.UTC), start.plusMinutes(minutes).toInstant(ZoneOffset.UTC))
                : null;
        record(recordId, registration, window);
    }

    public void deleted(String recordId, RegistrationNumber registration) {
        record(recordId, registration, null);
    }

    private void record(String recordId, RegistrationNumber registration, AircraftSchedule.Window window) {
        for (int attempt = 1; ; attempt++) {
            AircraftStream stream = eventStore.load(registration);
            if (!stream.exists() || Objects.equals(stream.state().schedule().maintenance().get(recordId), window)) {
                return;
            }
            AircraftEvent event = window == null
                    ? new MaintenanceWindowCleared(recordId)
                    : new MaintenanceWindowSet(recordId, window.start(), window.end());
            try {
                eventStore.append(registration, stream.version(), List.of(event));
                return;
            } catch (ConcurrencyException e) {
                if (attempt == ATTEMPTS) {
                    throw e;
                }
            }
        }
    }
}
