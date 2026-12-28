package aisafe.aircrafts.infrastructure.eventstore;

import aisafe.aircrafts.domain.AircraftState;
import aisafe.aircrafts.domain.AircraftStream;
import aisafe.aircrafts.domain.RegistrationNumber;
import aisafe.aircrafts.infrastructure.readmodel.AircraftProjection;
import aisafe.aircrafts.infrastructure.replication.AircraftReplica;
import aisafe.shared.infrastructure.messaging.EventPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * The {@code aircraft.created}, {@code aircraft.updated} and {@code aircraft.deleted} events of
 * Assignment 2, as a projection of the event store: they feed the read models (CQRS) of this
 * service, airports-routes and flight-ops. One event of the store gives one message, with the
 * aircraft as it was after it, the stream's version, and the event's time as stamp (the read
 * models keep the change with the latest stamp).
 *
 * <p>Every replica tries; the one that locks the shared checkpoint publishes the next batch (into
 * its outbox, sent by the relay of Assignment 2) and moves the checkpoint, the others wait for it.
 * If a replica stops between the two, the batch is published again: the read models keep the
 * highest version, so a repeated message changes nothing.</p>
 */
@Component
@ConditionalOnProperty(name = "aisafe.events.enabled", havingValue = "true")
public class AircraftEventPublication {

    static final String NAME = "a2-events";
    private static final int BATCH = 200;
    private static final Logger log = LoggerFactory.getLogger(AircraftEventPublication.class);

    private final EventStoreDatabase eventStore;
    private final JdbcAircraftEventStore streams;
    private final EventPublisher events;
    private final AircraftEventCodec codec;
    private final TransactionTemplate outboxTransaction;

    public AircraftEventPublication(EventStoreDatabase eventStore, JdbcAircraftEventStore streams,
                                    EventPublisher events, AircraftEventCodec codec,
                                    PlatformTransactionManager transactionManager) {
        this.eventStore = eventStore;
        this.streams = streams;
        this.events = events;
        this.codec = codec;
        this.outboxTransaction = new TransactionTemplate(transactionManager);
    }

    @Scheduled(initialDelay = 0, fixedDelayString = "${aisafe.event-store.publication-delay-ms:500}")
    public void publish() {
        try {
            while (Boolean.TRUE.equals(eventStore.transactions().execute(status -> publishOnce()))) {
                // until no batch is left
            }
        } catch (DataAccessException e) {
            log.warn("aircraft.* events waiting for the event store: {}", e.getMessage());
        }
    }

    /** @return whether a full batch was published (there may be more) */
    private boolean publishOnce() {
        long position = eventStore.jdbc()
                .sql("SELECT position FROM aircraft_projection_checkpoint WHERE name = ? FOR UPDATE")
                .param(NAME).query(Long.class).single();
        List<Row> rows = eventStore.jdbc().sql("""
                        SELECT global_position, stream_id, version, type, occurred_at FROM aircraft_event
                        WHERE global_position > ? ORDER BY global_position LIMIT ?""")
                .params(position, BATCH)
                .query((rs, n) -> new Row(rs.getLong("global_position"), rs.getString("stream_id"),
                        rs.getLong("version"), rs.getString("type"),
                        rs.getObject("occurred_at", OffsetDateTime.class).toInstant().toEpochMilli()))
                .list();
        if (rows.isEmpty()) {
            return false;
        }
        outboxTransaction.executeWithoutResult(status -> rows.forEach(this::publish));
        eventStore.jdbc().sql("UPDATE aircraft_projection_checkpoint SET position = ? WHERE name = ?")
                .params(rows.getLast().position(), NAME).update();
        return rows.size() == BATCH;
    }

    private void publish(Row row) {
        if (!codec.changesTheAircraft(row.type())) {
            return; // a reservation or a maintenance window: the aircraft the events carry is the same
        }
        if (row.type().equals("AircraftRemoved")) {
            events.changed(AircraftProjection.ENTITY, "deleted", row.stream(), null, null, null,
                    row.stamp(), JdbcAircraftEventStore.STAMP_NODE);
            return;
        }
        AircraftStream stream = streams.loadUpTo(new RegistrationNumber(row.stream()), row.version());
        AircraftState state = stream.state();
        AircraftReplica data = new AircraftReplica(state.registration(), state.status(), state.manufacturingDate(),
                state.modelName(), state.seatCapacity(), state.range(), state.features());
        String change = row.type().equals("AircraftRegistered") ? "created" : "updated";
        events.changed(AircraftProjection.ENTITY, change, row.stream(), state.status(), stream.version(), data,
                row.stamp(), JdbcAircraftEventStore.STAMP_NODE);
    }

    private record Row(long position, String stream, long version, String type, long stamp) {
    }
}
