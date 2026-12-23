package aisafe.aircrafts.application.dtos;

import aisafe.aircrafts.domain.AircraftEvent;
import aisafe.aircrafts.domain.RecordedAircraftEvent;

import java.time.Instant;

/** One event of an aircraft's stream, with who caused it: a line of its audit trail. */
public record AircraftEventResponse(long version, String type, int schemaVersion, AircraftEvent data,
                                    String principal, String via, String correlationId, Instant occurredAt) {

    public static AircraftEventResponse from(RecordedAircraftEvent recorded) {
        return new AircraftEventResponse(recorded.version(), recorded.event().getClass().getSimpleName(),
                recorded.schemaVersion(), recorded.event(), recorded.principal(), recorded.via(),
                recorded.correlationId(), recorded.occurredAt());
    }
}
