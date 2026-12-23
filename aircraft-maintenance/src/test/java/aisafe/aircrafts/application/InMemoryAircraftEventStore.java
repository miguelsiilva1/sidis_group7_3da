package aisafe.aircrafts.application;

import aisafe.aircrafts.domain.AircraftEvent;
import aisafe.aircrafts.domain.AircraftEventStore;
import aisafe.aircrafts.domain.AircraftState;
import aisafe.aircrafts.domain.AircraftStream;
import aisafe.aircrafts.domain.RecordedAircraftEvent;
import aisafe.aircrafts.domain.RegistrationNumber;
import aisafe.shared.domain.ConcurrencyException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** An event store in memory, for the use cases' tests: the same rules as the real one, no snapshots. */
public class InMemoryAircraftEventStore implements AircraftEventStore {

    private final Map<String, List<RecordedAircraftEvent>> streams = new HashMap<>();

    public List<AircraftEvent> eventsOf(RegistrationNumber registration) {
        return streams.getOrDefault(registration.getNumber(), List.of()).stream().map(RecordedAircraftEvent::event).toList();
    }

    @Override
    public AircraftStream load(RegistrationNumber registration) {
        return loadAt(registration, Instant.MAX);
    }

    @Override
    public AircraftStream loadAt(RegistrationNumber registration, Instant at) {
        AircraftState state = null;
        long version = 0;
        for (RecordedAircraftEvent recorded : streams.getOrDefault(registration.getNumber(), List.of())) {
            if (recorded.occurredAt().isAfter(at)) {
                break;
            }
            state = AircraftState.apply(state, registration.getNumber(), recorded.event());
            version = recorded.version();
        }
        return new AircraftStream(registration, state, version);
    }

    @Override
    public List<RecordedAircraftEvent> history(RegistrationNumber registration) {
        return List.copyOf(streams.getOrDefault(registration.getNumber(), List.of()));
    }

    @Override
    public AircraftStream append(RegistrationNumber registration, long expectedVersion, List<AircraftEvent> events) {
        List<RecordedAircraftEvent> stream = streams.computeIfAbsent(registration.getNumber(), k -> new ArrayList<>());
        if (stream.size() != expectedVersion) {
            throw new ConcurrencyException("expected " + expectedVersion + ", stream at " + stream.size());
        }
        for (AircraftEvent event : events) {
            stream.add(new RecordedAircraftEvent(stream.size() + 1, event, 1, "test", null, null, Instant.now()));
        }
        return load(registration);
    }
}
