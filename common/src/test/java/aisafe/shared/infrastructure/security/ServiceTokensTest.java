package aisafe.shared.infrastructure.security;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Client Credentials against a real HTTP server on localhost, in the place of Keycloak. */
class ServiceTokensTest {

    private HttpServer keycloak;
    private final AtomicInteger requests = new AtomicInteger();
    private volatile int status = 200;
    private volatile long expiresIn = 900;
    private volatile String authorization;
    private volatile String body;

    @BeforeEach
    void setUp() throws IOException {
        keycloak = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        keycloak.createContext("/token", exchange -> {
            int n = requests.incrementAndGet();
            authorization = exchange.getRequestHeaders().getFirst("Authorization");
            body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] answer = ("{\"access_token\":\"token-" + n + "\",\"expires_in\":" + expiresIn + "}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        keycloak.start();
    }

    @AfterEach
    void tearDown() {
        keycloak.stop(0);
    }

    private ServiceTokens tokens() {
        return new ServiceTokens("", "flight-ops-0", "", "http://127.0.0.1:" + keycloak.getAddress().getPort() + "/token",
                "flight-ops", "client-secret", InternalHttp.plain());
    }

    @Test
    void ensureTheServiceAsksWithItsClientIdAndSecret() {
        assertEquals("token-1", tokens().current());
        assertEquals("grant_type=client_credentials", body);
        assertEquals("Basic " + Base64.getEncoder().encodeToString("flight-ops:client-secret".getBytes(StandardCharsets.UTF_8)),
                authorization);
    }

    @Test
    void ensureTheTokenIsKeptWhileItIsValid() {
        ServiceTokens tokens = tokens();

        assertEquals("token-1", tokens.current());
        assertEquals("token-1", tokens.current());
        assertEquals(1, requests.get());
    }

    @Test
    void ensureTheTokenIsRenewedBeforeItExpires() {
        ServiceTokens tokens = tokens();
        assertEquals("token-1", tokens.current());

        later(tokens, 719);
        assertEquals("token-1", tokens.current());
        later(tokens, 725); // four fifths of the 900 s have passed
        assertEquals("token-2", tokens.current());
    }

    @Test
    void ensureAValidTokenIsStillUsedWhenKeycloakFails() {
        ServiceTokens tokens = tokens();
        assertEquals("token-1", tokens.current());
        status = 503;

        later(tokens, 800);
        assertEquals("token-1", tokens.current());
        later(tokens, 802); // asked a moment ago: not again yet
        assertEquals("token-1", tokens.current());
        assertEquals(2, requests.get());

        later(tokens, 899); // too close to its end to be sent
        assertThrows(ServiceTokenException.class, tokens::current);
    }

    private static void later(ServiceTokens tokens, long secondsFromNow) {
        tokens.clock = Clock.offset(Clock.systemUTC(), Duration.ofSeconds(secondsFromNow));
    }

    @Test
    void ensureNoTokenAtAllIsAnError() {
        status = 401;

        assertThrows(ServiceTokenException.class, tokens()::current);
    }

    @Test
    void ensureWithoutATokenItFailsAtOnceForAMomentAndThenAsksAgain() {
        ServiceTokens tokens = tokens();
        status = 503;
        assertThrows(ServiceTokenException.class, tokens::current);
        assertThrows(ServiceTokenException.class, tokens::current);
        assertEquals(1, requests.get());

        status = 200;
        later(tokens, 6);
        assertEquals("token-2", tokens.current());
    }

    @Test
    void ensureAServiceWithoutIdentityDoesNotStart() {
        assertThrows(IllegalStateException.class,
                () -> new ServiceTokens("", "flight-ops-0", "", "", "", "", InternalHttp.plain()));
    }
}
