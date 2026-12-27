package aisafe.fleet.infrastructure.grpc;

import aisafe.fleet.domain.FleetUnavailableException;
import aisafe.fleet.domain.RouteInfo;
import aisafe.fleet.infrastructure.RouteQueries;
import aisafe.grpc.routes.v1.GetRouteRequest;
import aisafe.grpc.routes.v1.Route;
import aisafe.grpc.routes.v1.RouteQueriesGrpc;
import aisafe.shared.infrastructure.security.ServiceTokenException;
import aisafe.shared.infrastructure.security.ServiceTokens;
import io.grpc.ChannelCredentials;
import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.StatusRuntimeException;
import io.grpc.TlsChannelCredentials;
import io.grpc.stub.MetadataUtils;
import io.micrometer.core.instrument.binder.grpc.ObservationGrpcClientInterceptor;
import io.micrometer.observation.ObservationRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.ssl.SslManagerBundle;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Contract C2 over gRPC ({@code route_queries.proto} in the module grpc-contracts), only with
 * {@code aisafe.grpc.routes.enabled=true}. It takes the place of {@code GET /internal/routes/...} and of the
 * query {@code route.get} over RabbitMQ.
 *
 * <p>One HTTP/2 connection to each replica of airports-routes, used in turns (round robin). A call carries
 * this service's own token and the correlation id, and has as deadline the mandatory timeout of the calls to
 * airports-routes (950 ms), which also stops the work on the other side. gRPC's own retries are off, so that
 * {@code AirportsRoutesResilience} alone decides how many attempts there are.</p>
 */
@Component
@ConditionalOnProperty(name = "aisafe.grpc.routes.enabled", havingValue = "true")
public class GrpcRouteQueries implements RouteQueries, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(GrpcRouteQueries.class);
    static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);
    static final Metadata.Key<String> CORRELATION_ID = Metadata.Key.of("x-correlation-id", Metadata.ASCII_STRING_MARSHALLER);

    private final ManagedChannel channel;
    private final RouteQueriesGrpc.RouteQueriesBlockingStub routes;
    private final ServiceTokens serviceTokens;
    private final long deadlineMs;

    /**
     * @param target    the name of the replicas, e.g. {@code dns:///airports-routes-grpc...:9082}
     * @param authority the name in the certificate of airports-routes, when it is not the one of the target
     */
    @Autowired
    public GrpcRouteQueries(@Value("${aisafe.grpc.routes.target}") String target,
                            @Value("${aisafe.grpc.routes.authority:}") String authority,
                            @Value("${aisafe.resilience.airports-routes.timeout-ms:950}") long deadlineMs,
                            @Value("${aisafe.tls.bundle:}") String bundle, SslBundles bundles,
                            ServiceTokens serviceTokens, ObjectProvider<ObservationRegistry> observations) {
        this(channel(target, authority, bundle.isBlank() ? InsecureChannelCredentials.create()
                        : mutualTls(bundles.getBundle(bundle).getManagers()),
                observations.getIfAvailable(() -> ObservationRegistry.NOOP)), serviceTokens, deadlineMs);
    }

    public GrpcRouteQueries(ManagedChannel channel, ServiceTokens serviceTokens, long deadlineMs) {
        this.channel = channel;
        this.routes = RouteQueriesGrpc.newBlockingStub(channel);
        this.serviceTokens = serviceTokens;
        this.deadlineMs = deadlineMs;
    }

    private static ManagedChannel channel(String target, String authority, ChannelCredentials credentials,
                                          ObservationRegistry observations) {
        ManagedChannelBuilder<?> builder = Grpc.newChannelBuilder(target, credentials)
                .defaultLoadBalancingPolicy("round_robin")
                .disableRetry()
                // A replica that dies without closing the connection (a VM lost) is noticed in about 13 s
                .keepAliveTime(10, TimeUnit.SECONDS)
                .keepAliveTimeout(3, TimeUnit.SECONDS)
                .keepAliveWithoutCalls(true)
                // Never idle: the calls are few, and each would otherwise pay for a new connection to a replica
                .idleTimeout(365, TimeUnit.DAYS)
                .intercept(new ObservationGrpcClientInterceptor(observations));
        if (!authority.isBlank()) {
            builder.overrideAuthority(authority);
        }
        ManagedChannel channel = builder.build();
        // Connects now, and not in the first call, whose deadline would also pay for it
        channel.getState(true);
        return channel;
    }

    private static ChannelCredentials mutualTls(SslManagerBundle managers) {
        return TlsChannelCredentials.newBuilder()
                .keyManager(managers.getKeyManagers())
                .trustManager(managers.getTrustManagers())
                .build();
    }

    @Override
    public Optional<RouteInfo> find(String origin, String destination) {
        GetRouteRequest request = GetRouteRequest.newBuilder()
                .setOriginIataCode(origin)
                .setDestinationIataCode(destination)
                .build();
        try {
            return Optional.of(toRouteInfo(routes
                    .withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS)
                    .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers()))
                    .getRoute(request)));
        } catch (StatusRuntimeException e) {
            return switch (e.getStatus().getCode()) {
                // INVALID_ARGUMENT: a code that cannot exist, as over RabbitMQ (CommandBus.query)
                case NOT_FOUND, INVALID_ARGUMENT -> Optional.empty();
                default -> throw unavailable(origin, destination, e.getStatus().toString());
            };
        } catch (ServiceTokenException e) {
            throw unavailable(origin, destination, e.getMessage());
        }
    }

    private static FleetUnavailableException unavailable(String origin, String destination, String reason) {
        log.warn("airports-routes did not answer gRPC GetRoute {}-{}: {}", origin, destination, reason);
        return new FleetUnavailableException("airports-routes is not available, try again.");
    }

    private Metadata headers() {
        Metadata headers = new Metadata();
        headers.put(AUTHORIZATION, "Bearer " + serviceTokens.current());
        String correlationId = MDC.get("correlationId");
        if (correlationId != null) {
            headers.put(CORRELATION_ID, correlationId);
        }
        return headers;
    }

    static RouteInfo toRouteInfo(Route route) {
        return new RouteInfo(route.getOriginIataCode(), route.getDestinationIataCode(), statusOf(route),
                route.hasEstimatedFlightTime() ? route.getEstimatedFlightTime() : null,
                route.hasMinimumCapacity() ? route.getMinimumCapacity() : null,
                route.hasMinimumRange() ? route.getMinimumRange() : null,
                route.hasDistanceKm() ? route.getDistanceKm() : null);
    }

    /** A status this version does not know is not null, which would be taken as active: no flight is scheduled on it. */
    private static String statusOf(Route route) {
        return switch (route.getStatus()) {
            case ROUTE_STATUS_ACTIVE -> "ACTIVE";
            case ROUTE_STATUS_INACTIVE -> "INACTIVE";
            case ROUTE_STATUS_SUSPENDED -> "SUSPENDED";
            case ROUTE_STATUS_UNSPECIFIED, UNRECOGNIZED -> "UNKNOWN";
        };
    }

    @Override
    public void destroy() throws InterruptedException {
        if (!channel.shutdown().awaitTermination(2, TimeUnit.SECONDS)) {
            channel.shutdownNow();
        }
    }
}
