package aisafe.aircrafts.domain;

import java.time.Instant;

/**
 * An event as stored, with what the audit trail needs: who caused it ({@code principal}, from the
 * JWT), the service it came through when another service sent it ({@code via}), and the
 * correlation id of the request or Saga.
 */
public record RecordedAircraftEvent(long version, AircraftEvent event, int schemaVersion, String principal,
                                    String via, String correlationId, Instant occurredAt) {
}
