package aisafe.aircrafts.infrastructure.eventstore;

import aisafe.aircrafts.domain.AircraftEvent;
import aisafe.aircrafts.domain.AircraftEventStore;
import aisafe.aircrafts.domain.AircraftState;
import aisafe.aircrafts.domain.AircraftStream;
import aisafe.aircrafts.domain.RecordedAircraftEvent;
import aisafe.aircrafts.domain.RegistrationNumber;
import aisafe.shared.domain.ConcurrencyException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The aircraft event store on the PostgreSQL shared by the replicas ({@link EventStoreDatabase}).
 *
 * <p>Appending checks the expected version and inserts the events with the next versions; the
 * unique (stream, version) refuses a second writer that expected the same version. A snapshot of
 * the state is stored after every {@value #SNAPSHOT_EVERY} events of a stream, and loading starts
 * from the latest one and replays only the events after it.</p>
 */
@Component
public class JdbcAircraftEventStore implements AircraftEventStore {

    /** The stamp node of the changes stamped by this store, for the read models (who stamped it). */
    public static final String STAMP_NODE = "event-store";

    /** N = 5 + (G mod 7), with G = 7 (Assignment 3, Table 1). */
    static final int SNAPSHOT_EVERY = 5;

    private final EventStoreDatabase database;
    private final AircraftEventCodec codec;
    private final EventCauses causes;
    private final ApplicationEventPublisher publisher;

    public JdbcAircraftEventStore(EventStoreDatabase database, AircraftEventCodec codec, EventCauses causes,
                                  ApplicationEventPublisher publisher) {
        this.database = database;
        this.codec = codec;
        this.causes = causes;
        this.publisher = publisher;
    }

    @Override
    public AircraftStream load(RegistrationNumber registration) {
        return loadUpTo(registration, Long.MAX_VALUE);
    }

    @Override
    public AircraftStream loadAt(RegistrationNumber registration, Instant at) {
        Optional<Long> version = database.jdbc()
                .sql("SELECT max(version) FROM aircraft_event WHERE stream_id = ? AND occurred_at <= ?")
                .params(registration.getNumber(), OffsetDateTime.ofInstant(at, ZoneOffset.UTC))
                .query(Long.class).optional();
        return version.map(v -> loadUpTo(registration, v)).orElseGet(() -> AircraftStream.empty(registration));
    }

    /** The stream after its events up to {@code maxVersion}. */
    public AircraftStream loadUpTo(RegistrationNumber registration, long maxVersion) {
        String stream = registration.getNumber();
        Optional<Snapshot> snapshot = database.jdbc().sql("""
                        SELECT version, state FROM aircraft_snapshot
                        WHERE stream_id = ? AND version <= ? AND schema_version = ?
                        ORDER BY version DESC LIMIT 1""")
                .params(stream, maxVersion, AircraftEventCodec.STATE_SCHEMA_VERSION)
                .query((rs, n) -> new Snapshot(rs.getLong("version"), codec.readState(rs.getString("state"))))
                .optional();
        AircraftState state = snapshot.map(Snapshot::state).orElse(null);
        long version = snapshot.map(Snapshot::version).orElse(0L);
        List<StoredEvent> events = database.jdbc().sql("""
                        SELECT version, type, schema_version, payload FROM aircraft_event
                        WHERE stream_id = ? AND version > ? AND version <= ?
                        ORDER BY version""")
                .params(stream, version, maxVersion)
                .query((rs, n) -> new StoredEvent(rs.getLong("version"), rs.getString("type"),
                        rs.getInt("schema_version"), rs.getString("payload")))
                .list();
        for (StoredEvent event : events) {
            state = AircraftState.apply(state, stream, codec.read(event.type(), event.schemaVersion(), event.payload()));
            version = event.version();
        }
        return new AircraftStream(registration, state, version);
    }

    @Override
    public List<RecordedAircraftEvent> history(RegistrationNumber registration) {
        return database.jdbc().sql("""
                        SELECT version, type, schema_version, payload, principal, via, correlation_id, occurred_at
                        FROM aircraft_event WHERE stream_id = ? ORDER BY version""")
                .param(registration.getNumber())
                .query((rs, n) -> new RecordedAircraftEvent(rs.getLong("version"),
                        codec.read(rs.getString("type"), rs.getInt("schema_version"), rs.getString("payload")),
                        rs.getInt("schema_version"), rs.getString("principal"), rs.getString("via"),
                        rs.getString("correlation_id"), rs.getObject("occurred_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    @Override
    public AircraftStream append(RegistrationNumber registration, long expectedVersion, List<AircraftEvent> events) {
        if (events.isEmpty()) {
            throw new IllegalArgumentException("Nothing to append to " + registration.getNumber());
        }
        EventCauses.Cause cause = causes.current();
        AircraftStream after;
        try {
            after = database.transactions().execute(tx -> appendInTransaction(registration, expectedVersion, events, cause));
        } catch (DuplicateKeyException e) {
            throw versionMismatch(registration);
        }
        publisher.publishEvent(new AircraftStreamChanged(after));
        return after;
    }

    private AircraftStream appendInTransaction(RegistrationNumber registration, long expectedVersion,
                                               List<AircraftEvent> events, EventCauses.Cause cause) {
        // One append at a time across the replicas (V2__append_lock_and_checkpoints.sql)
        database.jdbc().sql("SELECT id FROM aircraft_event_lock WHERE id = 1 FOR UPDATE").query(Integer.class).single();
        AircraftStream current = load(registration);
        if (current.version() != expectedVersion) {
            throw versionMismatch(registration);
        }
        String stream = registration.getNumber();
        OffsetDateTime last = database.jdbc().sql("SELECT max(occurred_at) FROM aircraft_event WHERE stream_id = ?")
                .param(stream).query(OffsetDateTime.class).optional().orElse(null);
        AircraftState state = current.state();
        long version = expectedVersion;
        for (AircraftEvent event : events) {
            version++;
            OffsetDateTime now = occurredAfter(last);
            last = now;
            state = AircraftState.apply(state, stream, event);
            database.jdbc().sql("""
                            INSERT INTO aircraft_event (event_id, stream_id, version, type, schema_version, payload,
                                                        principal, via, correlation_id, occurred_at)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(UUID.randomUUID(), stream, version, codec.type(event), codec.schemaVersion(event),
                            codec.write(event), cause.principal(), cause.via(), cause.correlationId(), now)
                    .update();
            if (version % SNAPSHOT_EVERY == 0) {
                database.jdbc().sql("""
                                INSERT INTO aircraft_snapshot (stream_id, version, schema_version, state, occurred_at)
                                VALUES (?, ?, ?, ?, ?)""")
                        .params(stream, version, AircraftEventCodec.STATE_SCHEMA_VERSION, codec.writeState(state), now)
                        .update();
            }
        }
        return new AircraftStream(registration, state, version);
    }

    /**
     * Now, to the millisecond, and later than the stream's previous event even when it was
     * appended by a replica whose clock is ahead, or in the same millisecond: the read models order
     * the changes of an aircraft by this time ({@code stamp} of the {@code aircraft.*} events).
     */
    private static OffsetDateTime occurredAfter(OffsetDateTime previous) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
        if (previous == null || now.isAfter(previous)) {
            return now;
        }
        return previous.withOffsetSameInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS).plus(1, ChronoUnit.MILLIS);
    }

    /** The time of the change, as the read models stamp it: the occurred_at of the stream's event {@code version}. */
    public long stampOf(RegistrationNumber registration, long version) {
        return database.jdbc().sql("SELECT occurred_at FROM aircraft_event WHERE stream_id = ? AND version = ?")
                .params(registration.getNumber(), version)
                .query(OffsetDateTime.class).single().toInstant().toEpochMilli();
    }

    private static ConcurrencyException versionMismatch(RegistrationNumber registration) {
        return new ConcurrencyException("Aircraft " + registration.getNumber()
                + " has been changed by another request. Please refresh and try again.");
    }

    private record Snapshot(long version, AircraftState state) {
    }

    private record StoredEvent(long version, String type, int schemaVersion, String payload) {
    }
}
