package aisafe.aircrafts.infrastructure.replication;

import aisafe.aircrafts.domain.AircraftRepository;
import aisafe.shared.infrastructure.replication.ReplicaHandler;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * The aircraft of this replica as replicas: exported for the listings of the whole fleet and the
 * snapshots of the read models. Their changes are no longer replicated (see {@link #apply}).
 */
@Component
public class AircraftReplicaHandler implements ReplicaHandler<AircraftReplica> {

    public static final String TYPE = "aircrafts";

    private final AircraftRepository aircraftRepository;

    public AircraftReplicaHandler(AircraftRepository aircraftRepository) {
        this.aircraftRepository = aircraftRepository;
    }

    @Override public String type() { return TYPE; }
    @Override public int order() { return 40; }
    @Override public boolean isCatalog() { return false; }
    @Override public Class<AircraftReplica> payloadType() { return AircraftReplica.class; }

    /**
     * Nothing to apply: since Assignment 3 every replica projects every aircraft from the shared
     * event store ({@code AircraftTableProjection}), and no replica sends aircraft replicas. One
     * still arriving from a replica of an older version must not overwrite the projection.
     */
    @Override
    public void apply(String key, AircraftReplica payload, Long version) {
    }

    @Override
    public void delete(String key) {
    }

    @Override
    public List<Item<AircraftReplica>> exportAll() {
        return aircraftRepository.findAll().stream()
                .map(a -> new Item<>(a.getRegistrationNumber().getNumber(), AircraftReplica.from(a),
                        aircraftRepository.findVersionFor(a.getRegistrationNumber())))
                .toList();
    }
}
