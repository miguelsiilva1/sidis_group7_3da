package aisafe.aircrafts.infrastructure.eventstore;

import aisafe.aircrafts.domain.AircraftModel;
import aisafe.aircrafts.domain.AircraftModelRepository;
import aisafe.aircrafts.domain.AircraftRepository;
import aisafe.aircrafts.domain.AircraftState;
import aisafe.aircrafts.domain.AircraftStream;
import aisafe.aircrafts.domain.RegistrationNumber;
import aisafe.aircrafts.infrastructure.persistence.jpa.RegistrationNumberJpaEmbeddable;
import aisafe.aircrafts.infrastructure.persistence.jpa.SpringDataAircraftRepository;
import aisafe.aircrafts.infrastructure.readmodel.AircraftProjection;
import aisafe.aircrafts.infrastructure.replication.AircraftReplica;
import aisafe.aircrafts.infrastructure.replication.AircraftReplicaHandler;
import aisafe.shared.infrastructure.readmodel.ReadModelStore;
import aisafe.shared.infrastructure.replication.Replicator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The aircraft table of this replica's own database, as a projection of the event store: what the
 * rest of the service reads (listings, maintenance, flight copies, the other services' queries).
 * Every replica projects every aircraft, so the A1 replication of aircraft is no longer needed.
 * The same change also goes to this replica's read model of aircraft (Assignment 2), which the
 * {@code aircraft.*} events would otherwise be the only source of.
 *
 * <p>An append made here is applied at once (read your writes on this replica). The appends of
 * the other replicas are read every {@code aisafe.event-store.projection-delay-ms}, after the
 * last event applied ({@code event_projection}). Each row keeps the version of its stream, the
 * aircraft's ETag. Position 0 means from scratch: the table is emptied and every event replayed
 * ({@link #rebuild}).</p>
 */
@Component
public class AircraftTableProjection {

    static final String NAME = "aircrafts";
    private static final int BATCH = 500;
    private static final Logger log = LoggerFactory.getLogger(AircraftTableProjection.class);

    private final EventStoreDatabase eventStore;
    private final JdbcAircraftEventStore streams;
    private final AircraftRepository aircraftRepository;
    private final SpringDataAircraftRepository springRepo;
    private final AircraftModelRepository modelRepository;
    private final JdbcTemplate jdbc;
    private final Replicator replicator;
    private final ReadModelStore readModel;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate ownTransaction;

    public AircraftTableProjection(EventStoreDatabase eventStore, JdbcAircraftEventStore streams,
                                   AircraftRepository aircraftRepository, SpringDataAircraftRepository springRepo,
                                   AircraftModelRepository modelRepository, JdbcTemplate jdbc, Replicator replicator,
                                   ReadModelStore readModel, ObjectMapper objectMapper,
                                   PlatformTransactionManager transactionManager) {
        this.eventStore = eventStore;
        this.streams = streams;
        this.aircraftRepository = aircraftRepository;
        this.springRepo = springRepo;
        this.modelRepository = modelRepository;
        this.jdbc = jdbc;
        this.replicator = replicator;
        this.readModel = readModel;
        this.objectMapper = objectMapper;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * An append made on this replica. In a transaction of its own: if it fails, the request that
     * appended still succeeds (its events are stored) and the next catch-up applies them.
     */
    @EventListener
    public void on(AircraftStreamChanged changed) {
        try {
            synchronized (this) {
                ownTransaction.executeWithoutResult(status -> apply(changed.stream()));
            }
        } catch (RuntimeException e) {
            log.warn("Aircraft {} not projected yet, the next catch-up will: {}",
                    changed.stream().registration().getNumber(), e.getMessage());
        }
    }

    @Scheduled(initialDelay = 0, fixedDelayString = "${aisafe.event-store.projection-delay-ms:500}")
    public void catchUp() {
        try {
            drain();
        } catch (RuntimeException e) {
            // The event store unreachable, or a model not here yet: the next run starts again from the same position
            log.warn("Aircraft projection behind, trying again: {}", e.getMessage());
        }
    }

    /** Empties the aircraft table and replays every event. @return the aircraft projected */
    public synchronized long rebuild() {
        ownTransaction.executeWithoutResult(status ->
                jdbc.update("UPDATE event_projection SET position = 0 WHERE name = ?", NAME));
        drain();
        return springRepo.count();
    }

    private synchronized void drain() {
        while (Boolean.TRUE.equals(ownTransaction.execute(status -> catchUpOnce()))) {
            // until no batch is left
        }
    }

    /** @return whether a batch was applied (there may be more) */
    private boolean catchUpOnce() {
        long position = jdbc.queryForObject("SELECT position FROM event_projection WHERE name = ?", Long.class, NAME);
        if (position == 0) {
            springRepo.deleteAll();
        }
        List<Long> positions = eventStore.jdbc()
                .sql("SELECT global_position FROM aircraft_event WHERE global_position > ? ORDER BY global_position LIMIT " + BATCH)
                .param(position).query(Long.class).list();
        if (positions.isEmpty()) {
            return false;
        }
        long last = positions.getLast();
        // Each aircraft once per batch, in its latest state: the result of all its events
        Set<String> changed = new LinkedHashSet<>(eventStore.jdbc()
                .sql("SELECT stream_id FROM aircraft_event WHERE global_position > ? AND global_position <= ? ORDER BY global_position")
                .params(position, last).query(String.class).list());
        for (String stream : changed) {
            apply(streams.load(new RegistrationNumber(stream)));
        }
        jdbc.update("UPDATE event_projection SET position = ? WHERE name = ?", last, NAME);
        return positions.size() == BATCH;
    }

    private void apply(AircraftStream stream) {
        String key = stream.registration().getNumber();
        if (stream.version() == 0) {
            return;
        }
        // The stamp of the last change, as the aircraft.* events carry it: what this replica exports
        // (snapshots and reconciliation of the read models) is ordered like the events
        long stamp = streams.stampOf(stream.registration(), stream.version());
        replicator.recordShared(AircraftReplicaHandler.TYPE, key, stamp, JdbcAircraftEventStore.STAMP_NODE, !stream.exists());
        // This replica's read model too, without waiting for the aircraft.* event: a replica that
        // starts next to a store already written gets no event for what was published before
        AircraftState state = stream.state();
        readModel.apply(AircraftProjection.ENTITY, key, stream.exists() ? objectMapper.valueToTree(new AircraftReplica(
                        key, state.status(), state.manufacturingDate(), state.modelName(), state.seatCapacity(),
                        state.range(), state.features())) : null,
                stream.version(), stamp, JdbcAircraftEventStore.STAMP_NODE);
        Long local = springRepo.findByRegistrationNumber(new RegistrationNumberJpaEmbeddable(key))
                .map(row -> row.getVersion())
                .orElse(null);
        if (!stream.exists()) {
            if (local != null) {
                aircraftRepository.findByRegistrationNumber(stream.registration()).ifPresent(aircraftRepository::delete);
            }
            return;
        }
        if (local != null && local >= stream.version()) {
            return;
        }
        // Models are a catalog on every replica; one just added may not be here yet: tried again later
        AircraftModel model = modelRepository.findByModelName(state.modelName())
                .orElseThrow(() -> new IllegalStateException("Model " + state.modelName() + " not on this replica yet"));
        aircraftRepository.save(state.toAircraft(model));
        springRepo.alignVersion(key, stream.version());
    }
}
