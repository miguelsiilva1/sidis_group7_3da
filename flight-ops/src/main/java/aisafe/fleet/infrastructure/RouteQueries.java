package aisafe.fleet.infrastructure;

import aisafe.fleet.domain.FleetUnavailableException;
import aisafe.fleet.domain.RouteInfo;

import java.util.Optional;

/**
 * Asks airports-routes for a route (contract C2) at this moment, in one attempt: the retries, the circuit
 * breaker and the timeout are put around it by the caller ({@code AirportsRoutesResilience}).
 */
public interface RouteQueries {

    /**
     * @return the route, or empty when airports-routes does not have it
     * @throws FleetUnavailableException if airports-routes did not answer
     */
    Optional<RouteInfo> find(String origin, String destination);
}
