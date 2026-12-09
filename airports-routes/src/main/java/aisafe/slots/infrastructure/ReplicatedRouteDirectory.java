package aisafe.slots.infrastructure;

import aisafe.routes.application.ViewRouteForServicesUseCase;
import aisafe.routes.application.dtos.RouteForServicesResponse;
import aisafe.routes.domain.RouteStatus;
import aisafe.shared.application.PeerQueries;
import aisafe.shared.domain.NotFoundException;
import aisafe.slots.application.RouteDirectory;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * The status of a route from the write model: this replica's, or the peer that holds it, as the
 * route query of contract C2 does ({@code RouteQueryHandler}).
 */
@Component
public class ReplicatedRouteDirectory implements RouteDirectory {

    private final ViewRouteForServicesUseCase viewRoute;
    private final PeerQueries peers;

    public ReplicatedRouteDirectory(ViewRouteForServicesUseCase viewRoute, PeerQueries peers) {
        this.viewRoute = viewRoute;
        this.peers = peers;
    }

    @Override
    public Optional<RouteStatus> statusOf(String origin, String destination) {
        try {
            return Optional.of(viewRoute.execute(origin, destination).status());
        } catch (NotFoundException notHere) {
            return peers.fetchFirst("/internal/routes/" + segment(origin) + "/" + segment(destination),
                    RouteForServicesResponse.class).map(RouteForServicesResponse::status);
        }
    }

    private static String segment(String value) {
        return UriUtils.encodePathSegment(value, StandardCharsets.UTF_8);
    }
}
