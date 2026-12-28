package aisafe.routes.infrastructure.grpc;

import aisafe.grpc.routes.v1.GetRouteRequest;
import aisafe.grpc.routes.v1.RouteQueriesGrpc;
import aisafe.routes.infrastructure.RouteLookup;
import aisafe.shared.infrastructure.security.JwtTokenValidator;
import io.grpc.ChannelCredentials;
import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.TlsChannelCredentials;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.ssl.DefaultSslBundleRegistry;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslStoreBundle;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

/**
 * Mutual TLS on the gRPC port. Who connects without a certificate of the group's CA never gets to the
 * service; who has one gets there, and is then asked for a token (UNAUTHENTICATED: these calls have none).
 */
class GrpcServerTlsTest {

    private static final String PASSWORD = "test-only";
    @TempDir static Path dir;
    private static SslBundle server;
    private static SslBundle client;
    private static SslBundle stranger;

    private GrpcServer grpc;
    private ManagedChannel channel;

    @BeforeAll
    static void makeCertificates() throws Exception {
        authority("ca");
        authority("other-ca");
        server = component("airports-routes", "ca");
        client = component("flight-ops", "ca");
        stranger = component("stranger", "other-ca");
    }

    @BeforeEach
    void start() {
        DefaultSslBundleRegistry bundles = new DefaultSslBundleRegistry("aisafe", server);
        JwtTokenValidator tokens = new JwtTokenValidator("dW5pdC10ZXN0cy1vbmx5LW5vdC1hLXJlYWwtc2VjcmV0LTAxMjM0NTY3ODk=");
        grpc = new GrpcServer(0, "aisafe", bundles, new RouteQueriesGrpcService(mock(RouteLookup.class)),
                new ServiceCallInterceptor(tokens, JsonMapper.shared(), "airports-routes-0"),
                new StaticListableBeanFactory().getBeanProvider(ObservationRegistry.class));
        grpc.start();
    }

    @AfterEach
    void stop() throws InterruptedException {
        channel.shutdownNow().awaitTermination(2, TimeUnit.SECONDS);
        grpc.stop();
    }

    @Test
    void ensureACertificateOfTheGroupsCaIsAccepted() {
        assertEquals(Status.Code.UNAUTHENTICATED, call(tls(client.getManagers().getKeyManagers())));
    }

    @Test
    void ensureNoCertificateIsRefused() {
        assertEquals(Status.Code.UNAVAILABLE, call(tls(null)));
    }

    @Test
    void ensureACertificateOfAnotherCaIsRefused() {
        assertEquals(Status.Code.UNAVAILABLE, call(tls(stranger.getManagers().getKeyManagers())));
    }

    @Test
    void ensurePlainTextIsRefused() {
        assertEquals(Status.Code.UNAVAILABLE, call(InsecureChannelCredentials.create()));
    }

    /** Every one of them trusts the server: what is tested is what the server accepts. */
    private static ChannelCredentials tls(javax.net.ssl.KeyManager[] identity) {
        TlsChannelCredentials.Builder credentials = TlsChannelCredentials.newBuilder()
                .trustManager(client.getManagers().getTrustManagers());
        return identity == null ? credentials.build() : credentials.keyManager(identity).build();
    }

    private Status.Code call(ChannelCredentials credentials) {
        channel = Grpc.newChannelBuilder("localhost:" + grpc.port(), credentials).disableRetry().build();
        return assertThrows(StatusRuntimeException.class, () -> RouteQueriesGrpc.newBlockingStub(channel)
                .withDeadlineAfter(10, TimeUnit.SECONDS)
                .getRoute(GetRouteRequest.getDefaultInstance())).getStatus().getCode();
    }

    // --- certificates, made with the keytool of the JDK that runs the tests ---

    private static void authority(String name) throws Exception {
        keytool("-genkeypair", "-alias", name, "-keystore", store(name), "-dname", "CN=" + name, "-ext", "bc:c=ca:true");
        keytool("-exportcert", "-alias", name, "-keystore", store(name), "-file", file(name + ".crt"));
    }

    private static SslBundle component(String name, String ca) throws Exception {
        keytool("-genkeypair", "-alias", name, "-keystore", store(name), "-dname", "CN=" + name);
        keytool("-certreq", "-alias", name, "-keystore", store(name), "-file", file(name + ".csr"));
        keytool("-gencert", "-alias", ca, "-keystore", store(ca), "-infile", file(name + ".csr"), "-outfile", file(name + ".crt"),
                "-ext", "san=dns:localhost");
        keytool("-importcert", "-alias", ca, "-keystore", store(name), "-file", file(ca + ".crt"));
        keytool("-importcert", "-alias", name, "-keystore", store(name), "-file", file(name + ".crt"));
        keytool("-importcert", "-alias", ca, "-keystore", store(name + "-trust"), "-file", file(ca + ".crt"));
        return SslBundle.of(SslStoreBundle.of(load(name), PASSWORD, load(name + "-trust")));
    }

    private static void keytool(String... arguments) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "keytool").toString()));
        command.addAll(List.of(arguments));
        command.addAll(List.of("-storepass", PASSWORD, "-storetype", "PKCS12", "-noprompt"));
        if (List.of("-genkeypair").contains(arguments[0])) {
            command.addAll(List.of("-keyalg", "RSA", "-keysize", "2048", "-validity", "2"));
        }
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        assertEquals(0, process.waitFor(), output);
    }

    private static String store(String name) {
        return file(name + ".p12");
    }

    private static String file(String name) {
        return dir.resolve(name).toString();
    }

    private static KeyStore load(String name) throws Exception {
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(Path.of(store(name)))) {
            keyStore.load(in, PASSWORD.toCharArray());
        }
        return keyStore;
    }
}
