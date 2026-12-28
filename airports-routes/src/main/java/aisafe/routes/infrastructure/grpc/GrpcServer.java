package aisafe.routes.infrastructure.grpc;

import io.grpc.Grpc;
import io.grpc.InsecureServerCredentials;
import io.grpc.Server;
import io.grpc.ServerCredentials;
import io.grpc.TlsServerCredentials;
import io.micrometer.core.instrument.binder.grpc.ObservationGrpcServerInterceptor;
import io.micrometer.observation.ObservationRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.ssl.SslManagerBundle;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * The gRPC port of this service ({@code aisafe.grpc.server.port}), only with
 * {@code aisafe.grpc.server.enabled=true}. With {@code aisafe.tls.bundle} (profile {@code tls}) it asks for
 * mutual TLS, with the same certificates as the HTTP port.
 *
 * <p>A connection lives at most a minute: the client keeps one to each replica and only looks for new
 * replicas when it loses one, so this is what makes it find a replica that came back.</p>
 */
@Component
@ConditionalOnProperty(name = "aisafe.grpc.server.enabled", havingValue = "true")
public class GrpcServer implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(GrpcServer.class);
    /** The calls in progress, when the replica stops. They have a deadline of about 1 s. */
    private static final long STOP_TIMEOUT_S = 5;

    private final int port;
    private final ServerCredentials credentials;
    private final RouteQueriesGrpcService routes;
    private final ServiceCallInterceptor calls;
    private final ObservationRegistry observations;
    private Server server;
    private ExecutorService executor;

    public GrpcServer(@Value("${aisafe.grpc.server.port:9082}") int port,
                      @Value("${aisafe.tls.bundle:}") String bundle, SslBundles bundles,
                      RouteQueriesGrpcService routes, ServiceCallInterceptor calls,
                      ObjectProvider<ObservationRegistry> observations) {
        this.port = port;
        this.credentials = bundle.isBlank() ? InsecureServerCredentials.create() : mutualTls(bundles.getBundle(bundle).getManagers());
        this.routes = routes;
        this.calls = calls;
        this.observations = observations.getIfAvailable(() -> ObservationRegistry.NOOP);
    }

    static ServerCredentials mutualTls(SslManagerBundle managers) {
        return TlsServerCredentials.newBuilder()
                .keyManager(managers.getKeyManagers())
                .trustManager(managers.getTrustManagers())
                .clientAuth(TlsServerCredentials.ClientAuth.REQUIRE)
                .build();
    }

    @Override
    public synchronized void start() {
        executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            server = Grpc.newServerBuilderForPort(port, credentials)
                    .executor(executor)
                    .addService(routes)
                    // The last one added runs first: the trace covers also the refused calls
                    .intercept(calls)
                    .intercept(new ObservationGrpcServerInterceptor(observations))
                    .maxConnectionAge(60, TimeUnit.SECONDS)
                    .maxConnectionAgeGrace(10, TimeUnit.SECONDS)
                    .permitKeepAliveTime(5, TimeUnit.SECONDS)
                    .permitKeepAliveWithoutCalls(true)
                    .build()
                    .start();
        } catch (IOException e) {
            executor.close();
            throw new UncheckedIOException("gRPC port " + port + " could not be opened", e);
        }
        log.info("gRPC on port {}", server.getPort());
    }

    @Override
    public synchronized void stop() {
        if (server == null) {
            return;
        }
        server.shutdown();
        try {
            if (!server.awaitTermination(STOP_TIMEOUT_S, TimeUnit.SECONDS)) {
                server.shutdownNow();
            }
        } catch (InterruptedException e) {
            server.shutdownNow();
            Thread.currentThread().interrupt();
        }
        executor.shutdown();
        server = null;
    }

    @Override
    public synchronized boolean isRunning() {
        return server != null;
    }

    /** The port in use: another than the one asked for when that is 0 (tests). */
    public synchronized int port() {
        return server.getPort();
    }

    /** Opened last and closed after the replica said it is not ready ({@code ShutdownDrain}), as the HTTP port. */
    @Override
    public int getPhase() {
        return SmartLifecycle.DEFAULT_PHASE - 1024;
    }
}
