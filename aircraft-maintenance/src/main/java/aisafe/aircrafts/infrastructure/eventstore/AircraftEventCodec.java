package aisafe.aircrafts.infrastructure.eventstore;

import aisafe.aircrafts.domain.AircraftEvent;
import aisafe.aircrafts.domain.AircraftEvent.AircraftDetailsChanged;
import aisafe.aircrafts.domain.AircraftEvent.AircraftRegistered;
import aisafe.aircrafts.domain.AircraftEvent.AircraftRemoved;
import aisafe.aircrafts.domain.AircraftEvent.AircraftStatusChanged;
import aisafe.aircrafts.domain.AircraftState;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * The events and snapshots as stored: JSON, with the event's type and schema version.
 *
 * <p>Schema evolution: when the fields of an event change, its version in {@link #CURRENT} goes
 * up by one and an {@link Upcaster} from the previous version is added. Events already stored keep
 * their old JSON; when read, they go through the upcasters one version at a time, so the rest of
 * the code only knows the newest shape. Snapshots are not upcast: one of another state schema is
 * ignored and the state is replayed from the events.</p>
 */
@Component
public class AircraftEventCodec {

    /** The schema version each event type is written with now. */
    static final Map<String, Integer> CURRENT = Map.of(
            "AircraftRegistered", 1,
            "AircraftDetailsChanged", 1,
            "AircraftStatusChanged", 1,
            "AircraftRemoved", 1);

    /** The schema of the snapshots' state ({@link AircraftState}). */
    static final int STATE_SCHEMA_VERSION = 1;

    private static final Map<String, Class<? extends AircraftEvent>> TYPES = Map.of(
            "AircraftRegistered", AircraftRegistered.class,
            "AircraftDetailsChanged", AircraftDetailsChanged.class,
            "AircraftStatusChanged", AircraftStatusChanged.class,
            "AircraftRemoved", AircraftRemoved.class);

    /** Turns the JSON of one event type from {@code fromVersion} into {@code fromVersion + 1}. */
    public record Upcaster(String type, int fromVersion, UnaryOperator<JsonNode> change) {
    }

    private final ObjectMapper objectMapper;
    private final Map<String, Integer> current;
    private final List<Upcaster> upcasters;

    @Autowired
    public AircraftEventCodec(ObjectMapper objectMapper) {
        this(objectMapper, CURRENT, List.of());
    }

    AircraftEventCodec(ObjectMapper objectMapper, Map<String, Integer> current, List<Upcaster> upcasters) {
        this.objectMapper = objectMapper;
        this.current = current;
        this.upcasters = upcasters;
    }

    public String type(AircraftEvent event) {
        return event.getClass().getSimpleName();
    }

    public int schemaVersion(AircraftEvent event) {
        return current.get(type(event));
    }

    public String write(AircraftEvent event) {
        return objectMapper.writeValueAsString(event);
    }

    public AircraftEvent read(String type, int schemaVersion, String payload) {
        Class<? extends AircraftEvent> eventClass = TYPES.get(type);
        Integer newest = current.get(type);
        if (eventClass == null || newest == null || schemaVersion > newest) {
            throw new IllegalStateException("Unknown event " + type + " v" + schemaVersion);
        }
        JsonNode json = objectMapper.readTree(payload);
        for (int version = schemaVersion; version < newest; version++) {
            json = upcaster(type, version).change().apply(json);
        }
        return objectMapper.treeToValue(json, eventClass);
    }

    public String writeState(AircraftState state) {
        return objectMapper.writeValueAsString(state);
    }

    public AircraftState readState(String json) {
        return objectMapper.readValue(json, AircraftState.class);
    }

    private Upcaster upcaster(String type, int fromVersion) {
        return upcasters.stream()
                .filter(u -> u.type().equals(type) && u.fromVersion() == fromVersion)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No upcaster for " + type + " v" + fromVersion));
    }
}
