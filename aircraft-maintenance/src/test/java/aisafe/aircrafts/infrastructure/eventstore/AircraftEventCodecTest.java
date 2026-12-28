package aisafe.aircrafts.infrastructure.eventstore;

import aisafe.aircrafts.domain.AircraftEvent;
import aisafe.aircrafts.domain.AircraftEvent.AircraftRegistered;
import aisafe.aircrafts.domain.AircraftEvent.AircraftRemoved;
import aisafe.aircrafts.domain.AircraftEvent.AircraftStatusChanged;
import aisafe.aircrafts.domain.AircraftStatus;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AircraftEventCodecTest {

    private final ObjectMapper objectMapper = JsonMapper.builder().build();
    private final AircraftEventCodec codec = new AircraftEventCodec(objectMapper);

    @Test
    void ensureEventsAreReadAsWritten() {
        List<AircraftEvent> events = List.of(
                new AircraftRegistered("A320", LocalDate.of(2020, 1, 1), AircraftStatus.AVAILABLE, 150, 5000.0, List.of("WiFi")),
                new AircraftStatusChanged(AircraftStatus.INACTIVE),
                new AircraftRemoved());

        for (AircraftEvent event : events) {
            assertEquals(1, codec.schemaVersion(event));
            assertEquals(event, codec.read(codec.type(event), 1, codec.write(event)));
        }
    }

    /**
     * A future change, as the report describes it: say version 2 of AircraftStatusChanged renamed
     * "state" (version 1) to "status". The events stored as version 1 keep their JSON and are
     * converted when read.
     */
    @Test
    void ensureAnOlderSchemaIsUpcastWhenRead() {
        Map<String, Integer> current = new HashMap<>(AircraftEventCodec.CURRENT);
        current.put("AircraftStatusChanged", 2);
        AircraftEventCodec evolved = new AircraftEventCodec(objectMapper, current, List.of(
                new AircraftEventCodec.Upcaster("AircraftStatusChanged", 1, json -> {
                    ObjectNode node = (ObjectNode) json;
                    node.set("status", node.remove("state"));
                    return node;
                })));

        AircraftEvent read = evolved.read("AircraftStatusChanged", 1, "{\"state\":\"INACTIVE\"}");

        assertEquals(new AircraftStatusChanged(AircraftStatus.INACTIVE), read);
        assertEquals(2, evolved.schemaVersion(read));
    }

    @Test
    void ensureAnUnknownTypeOrNewerSchemaIsRefused() {
        assertThrows(IllegalStateException.class, () -> codec.read("AircraftRepainted", 1, "{}"));
        assertThrows(IllegalStateException.class, () -> codec.read("AircraftRemoved", 2, "{}"));
    }
}
