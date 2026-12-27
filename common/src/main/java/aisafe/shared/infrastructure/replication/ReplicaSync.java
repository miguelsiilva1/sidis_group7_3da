package aisafe.shared.infrastructure.replication;

import aisafe.shared.infrastructure.peers.PeerClient;
import aisafe.shared.infrastructure.security.ServiceTokenException;
import aisafe.shared.infrastructure.security.ServiceTokens;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.ObjectMapper;

import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Synchronisation with the peers (anti-entropy): this replica asks each peer for the catalogs
 * and for the records it should hold (as their home or as the home's successor), tombstones
 * included, and applies every change later than the one it knows.
 *
 * <ul>
 *   <li><b>On startup</b>, before the replica accepts traffic (it runs before any other startup
 *   task, and the replica only reports itself ready once it has finished). A replica with a new,
 *   empty disk (e.g. reborn on another VM) gets its data back from its peers.</li>
 *   <li><b>Every {@code aisafe.replication.sync-interval-ms}</b> (30 s by default). It restores a
 *   copy that is missing because a peer did not answer on startup, or because a replication
 *   command was given up after too many failed attempts.</li>
 * </ul>
 *
 * <p>A query replica ({@link ReplicaRole}) is not in the ring: it only takes a copy of the catalogs, which its
 * listings use, and the records come to its read model.</p>
 *
 * <p>Peers that do not answer are skipped and asked again in the next round.</p>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ReplicaSync implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ReplicaSync.class);

    private static final long RETRY_MS = 2_000;

    private final List<ReplicaHandler<?>> handlers;
    private final ReplicaRing ring;
    private final PeerClient peerClient;
    private final ServiceTokens serviceTokens;
    private final ReplicaApplier applier;
    private final ObjectMapper objectMapper;
    private final ReplicaRole role;
    private final AtomicBoolean started = new AtomicBoolean(false);

    public ReplicaSync(List<ReplicaHandler<?>> handlers, ReplicaRing ring, PeerClient peerClient,
                       ServiceTokens serviceTokens, ReplicaApplier applier, ObjectMapper objectMapper, ReplicaRole role) {
        this.handlers = handlers;
        this.ring = ring;
        this.peerClient = peerClient;
        this.serviceTokens = serviceTokens;
        this.applier = applier;
        this.objectMapper = objectMapper;
        this.role = role;
    }

    @Override
    public void run(ApplicationArguments args) {
        boolean complete = syncWithPeers(true);
        // A query replica starts with nothing: ready before it has the catalogs, it would answer empty
        // listings. It waits for the members (it is alive meanwhile, and gets no requests).
        while (role.isQuery() && !complete && !Thread.currentThread().isInterrupted()) {
            log.warn("No member answered with every catalog: this query replica is not ready, and asks again in {} ms", RETRY_MS);
            pause();
            complete = syncWithPeers(true);
        }
        started.set(true);
    }

    @Scheduled(initialDelayString = "${aisafe.replication.sync-interval-ms:30000}",
               fixedDelayString = "${aisafe.replication.sync-interval-ms:30000}")
    public void periodicSync() {
        // Not before the startup round has finished: both would apply the same changes
        if (started.get()) {
            syncWithPeers(false);
        }
    }

    /** @return whether at least one peer answered for each kind of entity asked */
    boolean syncWithPeers(boolean onStartup) {
        if (!ring.isEnabled() && !role.isQuery() || handlers.isEmpty()) {
            return true;
        }
        JavaType listType = objectMapper.getTypeFactory().constructCollectionType(List.class, ReplicaEnvelope.class);
        List<? extends ReplicaHandler<?>> asked = handlers.stream()
                .filter(handler -> !role.isQuery() || handler.isCatalog())
                .sorted(Comparator.comparingInt(ReplicaHandler::order))
                .toList();
        boolean complete = true;
        for (ReplicaHandler<?> handler : asked) {
            boolean answered = false;
            for (ReplicaRing.Member peer : ring.others()) {
                answered |= syncFrom(handler, peer, listType, onStartup);
            }
            complete &= answered;
        }
        return complete;
    }

    private static void pause() {
        try {
            Thread.sleep(RETRY_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** @return whether the peer answered */
    private boolean syncFrom(ReplicaHandler<?> handler, ReplicaRing.Member peer, JavaType listType, boolean onStartup) {
        HttpHeaders headers = new HttpHeaders();
        try {
            headers.setBearerAuth(serviceTokens.current());
        } catch (ServiceTokenException e) {
            // Keycloak may start after this replica: the next round tries again
            log.warn("Sync of {} from {}: {}, skipped", handler.type(), peer.nodeId(), e.getMessage());
            return false;
        }
        String path = "/internal/replicas/" + handler.type() + "?for=" + ring.self();
        PeerClient.PeerResponse response = peerClient.send(peer.url(), HttpMethod.GET, path, headers, null);
        if (!response.found()) {
            if (onStartup) {
                log.warn("Sync of {} from {} on startup: peer did not answer, skipped", handler.type(), peer.nodeId());
            }
            return false;
        }
        List<ReplicaEnvelope> changes;
        try {
            changes = objectMapper.readValue(response.body(), listType);
        } catch (RuntimeException e) {
            log.warn("Sync of {} from {}: unreadable answer, skipped: {}", handler.type(), peer.nodeId(), e.getMessage());
            return false;
        }
        int applied = 0;
        for (ReplicaEnvelope change : changes) {
            try {
                if (applier.apply(handler, change)) {
                    applied++;
                }
            } catch (RuntimeException e) {
                log.warn("Sync of {} {} from {} failed: {}", handler.type(), change.key(), peer.nodeId(), e.getMessage());
            }
        }
        if (onStartup || applied > 0) {
            log.info("Sync of {} from {}{}: {} of {} applied", handler.type(), peer.nodeId(),
                    onStartup ? " on startup" : "", applied, changes.size());
        }
        return true;
    }
}
