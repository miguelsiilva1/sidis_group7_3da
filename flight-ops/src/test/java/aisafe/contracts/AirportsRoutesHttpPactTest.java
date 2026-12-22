package aisafe.contracts;

import aisafe.fleet.domain.FlightCopy;
import aisafe.fleet.domain.RouteConflictException;
import aisafe.fleet.domain.RouteInfo;
import aisafe.fleet.domain.RouteNotFoundException;
import aisafe.fleet.infrastructure.HttpFleet;
import aisafe.shared.infrastructure.security.InternalHttp;
import aisafe.shared.infrastructure.security.ServiceTokens;
import au.com.dius.pact.consumer.MockServer;
import au.com.dius.pact.consumer.dsl.PactDslJsonBody;
import au.com.dius.pact.consumer.dsl.PactDslWithProvider;
import au.com.dius.pact.consumer.junit5.PactConsumerTestExt;
import au.com.dius.pact.consumer.junit5.PactTestFor;
import au.com.dius.pact.core.model.PactSpecVersion;
import au.com.dius.pact.core.model.V4Pact;
import au.com.dius.pact.core.model.annotations.Pact;
import au.com.dius.pact.core.model.annotations.PactDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.OffsetDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What flight-ops expects from the HTTP routes of airports-routes (contracts C2 and C5). Each test runs the
 * real {@link HttpFleet} against a server that answers as agreed, and writes the contract to {@code pacts/},
 * which airports-routes then verifies ({@code FlightOpsHttpPactTest}).
 */
@ExtendWith(PactConsumerTestExt.class)
@PactTestFor(providerName = "airports-routes", pactVersion = PactSpecVersion.V4)
@PactDirectory("../pacts")
class AirportsRoutesHttpPactTest {

    private static final String SECRET = "dW5pdC10ZXN0cy1vbmx5LW5vdC1hLXJlYWwtc2VjcmV0LTAxMjM0NTY3ODk=";
    private static final Map<String, String> JSON = Map.of("Content-Type", "application/json");

    @Pact(consumer = "flight-ops")
    V4Pact activeRoute(PactDslWithProvider builder) {
        return builder.given("the route OPO-LIS is active")
                .uponReceiving("a query for an active route")
                .method("GET").path("/internal/routes/OPO/LIS")
                .matchHeader("Authorization", "Bearer .+", "Bearer token")
                .willRespondWith().status(200).headers(JSON)
                .body(new PactDslJsonBody()
                        .stringValue("originIataCode", "OPO")
                        .stringValue("destinationIataCode", "LIS")
                        .stringValue("status", "ACTIVE")
                        .integerType("estimatedFlightTime", 45)
                        .integerType("minimumCapacity", 100)
                        .numberType("minimumRange", 280.0)
                        .numberType("distanceKm", 277.0))
                .toPact(V4Pact.class);
    }

    @Test
    @PactTestFor(pactMethod = "activeRoute")
    void readsAnActiveRoute(MockServer server) {
        RouteInfo route = fleet(server).findRoute("OPO", "LIS").orElseThrow();
        assertEquals("ACTIVE", route.status());
        assertEquals(100, route.minimumCapacity());
        assertEquals(277.0, route.distanceKm());
    }

    @Pact(consumer = "flight-ops")
    V4Pact unknownRoute(PactDslWithProvider builder) {
        return builder.given("there is no route OPO-CDG")
                .uponReceiving("a query for a route that does not exist")
                .method("GET").path("/internal/routes/OPO/CDG")
                .matchHeader("Authorization", "Bearer .+", "Bearer token")
                .willRespondWith().status(404)
                .toPact(V4Pact.class);
    }

    @Test
    @PactTestFor(pactMethod = "unknownRoute")
    void takes404AsNoRoute(MockServer server) {
        assertTrue(fleet(server).findRoute("OPO", "CDG").isEmpty());
    }

    @Pact(consumer = "flight-ops")
    V4Pact copyOfAFlight(PactDslWithProvider builder) {
        return copy(builder.given("the route OPO-LIS is active").uponReceiving("the copy of a flight"), "LIS", 200);
    }

    @Test
    @PactTestFor(pactMethod = "copyOfAFlight")
    void sendsTheCopyOfAFlight(MockServer server) {
        assertDoesNotThrow(() -> fleet(server).sendFlightToRoutes(flightTo("LIS")));
    }

    @Pact(consumer = "flight-ops")
    V4Pact copyWithoutRoute(PactDslWithProvider builder) {
        return copy(builder.given("there is no route OPO-CDG")
                .uponReceiving("the copy of a flight on a route that does not exist"), "CDG", 404);
    }

    @Test
    @PactTestFor(pactMethod = "copyWithoutRoute")
    void takes404OnACopyAsNoRoute(MockServer server) {
        assertThrows(RouteNotFoundException.class, () -> fleet(server).sendFlightToRoutes(flightTo("CDG")));
    }

    @Pact(consumer = "flight-ops")
    V4Pact copyOnInactiveRoute(PactDslWithProvider builder) {
        return copy(builder.given("the route OPO-MAD is not active")
                .uponReceiving("the copy of a new flight on a route that is not active"), "MAD", 409);
    }

    @Test
    @PactTestFor(pactMethod = "copyOnInactiveRoute")
    void takes409AsRouteNotActive(MockServer server) {
        assertThrows(RouteConflictException.class, () -> fleet(server).sendFlightToRoutes(flightTo("MAD")));
    }

    private static V4Pact copy(au.com.dius.pact.consumer.dsl.PactDslRequestWithoutPath request, String destination, int status) {
        return request.method("PUT").path("/internal/flights/pact-" + destination)
                .matchHeader("Authorization", "Bearer .+", "Bearer token")
                .headers(JSON)
                .body(new PactDslJsonBody()
                        .stringValue("id", "pact-" + destination)
                        .stringType("departureDateTime", "2031-01-01T10:00:00Z")
                        .stringType("arrivalDateTime", "2031-01-01T10:45:00Z")
                        .stringValue("status", "SCHEDULED")
                        .stringValue("originIataCode", "OPO")
                        .stringValue("destinationIataCode", destination)
                        .stringType("aircraftRegistration", "CS-TKA")
                        .integerType("version", 0))
                .willRespondWith().status(status)
                .toPact(V4Pact.class);
    }

    private static FlightCopy flightTo(String destination) {
        return new FlightCopy("pact-" + destination, OffsetDateTime.parse("2031-01-01T10:00:00Z"),
                OffsetDateTime.parse("2031-01-01T10:45:00Z"), "SCHEDULED", "OPO", destination, "CS-TKA", 0);
    }

    private static HttpFleet fleet(MockServer server) {
        return new HttpFleet(server.getUrl(), server.getUrl(), 1000, 5000,
                new ServiceTokens(SECRET, "flight-ops-0"), InternalHttp.plain());
    }
}
