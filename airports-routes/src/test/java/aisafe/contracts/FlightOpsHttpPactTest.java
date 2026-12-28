package aisafe.contracts;

import aisafe.airports.domain.IataCode;
import aisafe.routes.domain.Route;
import aisafe.routes.domain.RouteRepository;
import aisafe.routes.domain.RouteStatus;
import aisafe.shared.infrastructure.security.ServiceTokens;
import au.com.dius.pact.provider.junit5.HttpTestTarget;
import au.com.dius.pact.provider.junit5.PactVerificationContext;
import au.com.dius.pact.provider.junit5.PactVerificationInvocationContextProvider;
import au.com.dius.pact.provider.junitsupport.Provider;
import au.com.dius.pact.provider.junitsupport.State;
import au.com.dius.pact.provider.junitsupport.loader.PactFolder;
import org.apache.hc.core5.http.HttpRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * This service, running as it does in production, answers flight-ops as the contract in {@code pacts/}
 * says ({@code AirportsRoutesHttpPactTest} of flight-ops writes it). It has a database of its own: the states of
 * the contract change routes.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.datasource.url=jdbc:h2:mem:pact-http", "aisafe.slot-store.url=jdbc:h2:mem:pact-http-slots;MODE=PostgreSQL;DB_CLOSE_DELAY=-1"})
@Provider("airports-routes")
@PactFolder("../pacts")
class FlightOpsHttpPactTest {

    @Value("${local.server.port}") private int port;
    /** The consumer is flight-ops: its token, as one of its replicas would send it (the copies are its alone). */
    private ServiceTokens flightOps;
    @Value("${security.jwt.secret}") private String secret;
    @Autowired private RouteRepository routes;

    @BeforeEach
    void setUp(PactVerificationContext context) {
        context.setTarget(new HttpTestTarget("localhost", port));
        flightOps = new ServiceTokens(secret, "flight-ops-0");
    }

    @TestTemplate
    @ExtendWith(PactVerificationInvocationContextProvider.class)
    void answersAsAgreed(PactVerificationContext context, HttpRequest request) {
        // The token of the contract is only an example: a real one, of flight-ops, takes its place
        request.setHeader("Authorization", "Bearer " + flightOps.current());
        context.verifyInteraction();
    }

    @State("the route OPO-LIS is active")
    void routeActive() {
        assertTrue(routes.existsByOriginAndDestination(new IataCode("OPO"), new IataCode("LIS")));
    }

    @State("there is no route OPO-CDG")
    void noRoute() {
        assertFalse(routes.existsByOriginAndDestination(new IataCode("OPO"), new IataCode("CDG")));
    }

    @State("the route OPO-MAD is not active")
    void routeNotActive() {
        Route route = routes.findByOriginAndDestination(new IataCode("OPO"), new IataCode("MAD")).orElseThrow();
        route.changeStatus(RouteStatus.INACTIVE);
        routes.save(route);
    }
}
