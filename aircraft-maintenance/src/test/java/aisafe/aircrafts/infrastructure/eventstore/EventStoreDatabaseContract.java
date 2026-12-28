package aisafe.aircrafts.infrastructure.eventstore;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What the event store needs from its database, checked on H2 in PostgreSQL mode (the local default)
 * and on a real PostgreSQL (what the cluster runs): the same migration and the same answers.
 */
abstract class EventStoreDatabaseContract {

    abstract EventStoreDatabase database();

    @Test
    void ensureTheMigrationCreatesTheEmptyStore() {
        assertThat(count("aircraft_event")).isZero();
        assertThat(count("aircraft_snapshot")).isZero();
    }

    @Test
    void ensureTheSameVersionOfAStreamCannotBeAppendedTwice() {
        append("CS-TAA", 1);

        assertThatThrownBy(() -> append("CS-TAA", 1)).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void ensureEventsAreOrderedAcrossStreams() {
        append("CS-TAB", 1);
        append("CS-TAC", 1);
        append("CS-TAB", 2);

        List<String> order = database().jdbc()
                .sql("SELECT stream_id || '/' || version FROM aircraft_event WHERE stream_id IN ('CS-TAB', 'CS-TAC') ORDER BY global_position")
                .query(String.class).list();
        assertThat(order).containsExactly("CS-TAB/1", "CS-TAC/1", "CS-TAB/2");
    }

    private void append(String stream, long version) {
        database().jdbc().sql("""
                        INSERT INTO aircraft_event (event_id, stream_id, version, type, schema_version, payload, principal, occurred_at)
                        VALUES (?, ?, ?, 'AircraftRegistered', 1, '{}', 'test', ?)""")
                .params(UUID.randomUUID(), stream, version, OffsetDateTime.now())
                .update();
    }

    private long count(String table) {
        return database().jdbc().sql("SELECT count(*) FROM " + table).query(Long.class).single();
    }
}
