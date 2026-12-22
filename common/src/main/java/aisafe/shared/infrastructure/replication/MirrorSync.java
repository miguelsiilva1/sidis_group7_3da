package aisafe.shared.infrastructure.replication;

import aisafe.shared.infrastructure.peers.PeerClient;
import aisafe.shared.infrastructure.security.ServiceTokenException;
import aisafe.shared.infrastructure.security.ServiceTokens;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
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

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

/**
 * Keeps the two sets of replicas of a Blue-Green deployment with the same data. Each set is a ring of its own
 * ({@link ReplicaRing}); the other one is its mirror ({@code aisafe.mirror.peers}). Every
 * {@code aisafe.mirror.sync-interval-ms}, and before accepting traffic, a replica asks the mirror for what it
 * holds and applies what is newer. Both sets do it, so what was written to Green is in Blue for a rollback.
 *
 * <p>A record keeps its place: the one whose home is the first replica of the mirror gets as home the first
 * replica of this ring, and is held here by it and its successor. While the mirror does not exist (no
 * deployment going on), its names are not found and nothing is asked.</p>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class MirrorSync implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(MirrorSync.class);

    private final List<ReplicaHandler<?>> handlers;
    private final ReplicaRing ring;
    private final List<ReplicaRing.Member> mirror;
    private final PeerClient peerClient;
    private final ServiceTokens serviceTokens;
    private final ReplicaApplier applier;
    private final ObjectMapper objectMapper;
    private final Predicate<String> exists;
    private final AtomicBoolean started = new AtomicBoolean(false);

    @Autowired
    public MirrorSync(List<ReplicaHandler<?>> handlers, ReplicaRing ring,
                      @Value("${aisafe.mirror.peers:}") List<String> mirror, PeerClient peerClient,
                      ServiceTokens serviceTokens, ReplicaApplier applier, ObjectMapper objectMapper) {
        this(handlers, ring, mirror, peerClient, serviceTokens, applier, objectMapper, MirrorSync::hasAddress);
    }

    MirrorSync(List<ReplicaHandler<?>> handlers, ReplicaRing ring, List<String> mirror, PeerClient peerClient,
               ServiceTokens serviceTokens, ReplicaApplier applier, ObjectMapper objectMapper, Predicate<String> exists) {
        this.handlers = handlers;
        this.ring = ring;
        this.mirror = new ReplicaRing("", mirror).others();
        this.peerClient = peerClient;
        this.serviceTokens = serviceTokens;
        this.applier = applier;
        this.objectMapper = objectMapper;
        this.exists = exists;
    }

    @Override
    public void run(ApplicationArguments args) {
        sync();
        started.set(true);
    }

    @Scheduled(fixedDelayString = "${aisafe.mirror.sync-interval-ms:3000}")
    public void periodicSync() {
        // Not before the startup round has finished: both would apply the same changes
        if (started.get()) {
            sync();
        }
    }

    private void sync() {
        if (!ring.isEnabled()) {
            return;
        }
        List<ReplicaRing.Member> present = mirror.stream().filter(member -> exists.test(member.url())).toList();
        handlers.stream().sorted(Comparator.comparingInt(ReplicaHandler::order))
                .forEach(handler -> present.forEach(member -> syncFrom(handler, member)));
    }

    private void syncFrom(ReplicaHandler<?> handler, ReplicaRing.Member member) {
        int applied = 0;
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(serviceTokens.current());
            PeerClient.PeerResponse response = peerClient.send(member.url(), HttpMethod.GET,
                    "/internal/replicas/" + handler.type(), headers, null);
            if (!response.found()) {
                return;
            }
            JavaType listType = objectMapper.getTypeFactory().constructCollectionType(List.class, ReplicaEnvelope.class);
            List<ReplicaEnvelope> changes = objectMapper.readValue(response.body(), listType);
            for (ReplicaEnvelope change : changes) {
                ReplicaEnvelope here = inThisRing(change);
                if (here.home() == null || ring.holdersOf(here.home()).contains(ring.self())) {
                    applied += apply(handler, here, member);
                }
            }
        } catch (ServiceTokenException | tools.jackson.core.JacksonException e) {
            log.warn("Mirror {}: {} not read, tried again in the next round: {}", member.nodeId(), handler.type(), e.getMessage());
        }
        if (applied > 0) {
            log.info("Mirror {}: {} changes of {} applied", member.nodeId(), applied, handler.type());
        }
    }

    /** One change that cannot be applied does not stop the others. */
    private int apply(ReplicaHandler<?> handler, ReplicaEnvelope change, ReplicaRing.Member member) {
        try {
            return applier.apply(handler, change) ? 1 : 0;
        } catch (RuntimeException e) {
            log.warn("Mirror {}: {} {} not applied: {}", member.nodeId(), handler.type(), change.key(), e.getMessage());
            return 0;
        }
    }

    private ReplicaEnvelope inThisRing(ReplicaEnvelope change) {
        for (int i = 0; i < mirror.size(); i++) {
            if (mirror.get(i).nodeId().equals(change.home())) {
                return new ReplicaEnvelope(change.key(), ring.at(i), change.version(), change.payload(),
                        change.stamp(), change.stampNode(), change.deleted());
            }
        }
        return change;
    }

    private static boolean hasAddress(String url) {
        try {
            InetAddress.getByName(URI.create(url).getHost());
            return true;
        } catch (UnknownHostException e) {
            return false;
        }
    }
}
