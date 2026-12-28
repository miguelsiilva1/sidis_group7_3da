package aisafe.slots.infrastructure;

import aisafe.airports.domain.IataCode;
import aisafe.routes.application.dtos.RouteForServicesResponse;
import aisafe.routes.domain.Route;
import aisafe.routes.domain.RouteRepository;
import aisafe.routes.domain.RouteStatus;
import aisafe.shared.application.PeerQueries;
import aisafe.slots.application.RouteDirectory;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * The status of a route from the write model: this replica's, or the peer that holds it, as the
 * route query of contract C2 does ({@code RouteQueryHandler}). It asks the repository and not the use
 * case of C2: the not-found exception of a use case would roll back the transaction of the reservation.
 */
@Component
public class ReplicatedRouteDirectory implements RouteDirectory {

    private final RouteRepository routes;
    private final PeerQueries peers;

    public ReplicatedRouteDirectory(RouteRepository routes, PeerQueries peers) {
        this.routes = routes;
        this.peers = peers;
    }

    @Override
    public Optional<RouteStatus> statusOf(String origin, String destination) {
        return routes.findByOriginAndDestination(new IataCode(origin), new IataCode(destination))
                .map(Route::getStatus)
                .or(() -> peers.fetchFirst("/internal/routes/" + segment(origin) + "/" + segment(destination),
                        RouteForServicesResponse.class).map(RouteForServicesResponse::status));
    }

    private static String segment(String value) {
        return UriUtils.encodePathSegment(value, StandardCharsets.UTF_8);
    }
}
