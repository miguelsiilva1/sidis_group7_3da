package aisafe.aircrafts.domain;

import aisafe.shared.domain.ConcurrencyException;

import java.time.Instant;
import java.util.List;

/**
 * The aircraft event store (Assignment 3, WP1 c): one stream of events per aircraft, append-only,
 * shared by every replica of the service.
 */
public interface AircraftEventStore {

    /** The aircraft now (from its latest snapshot and the events after it). */
    AircraftStream load(RegistrationNumber registration);

    /** The aircraft as it was at {@code at}: after the last event recorded at or before it. */
    AircraftStream loadAt(RegistrationNumber registration, Instant at);

    /** Every event of the aircraft, oldest first. */
    List<RecordedAircraftEvent> history(RegistrationNumber registration);

    /**
     * Appends {@code events} after version {@code expectedVersion}, recording who caused them.
     *
     * @return the stream after them
     * @throws ConcurrencyException when the stream is no longer at {@code expectedVersion}
     */
    AircraftStream append(RegistrationNumber registration, long expectedVersion, List<AircraftEvent> events);
}
