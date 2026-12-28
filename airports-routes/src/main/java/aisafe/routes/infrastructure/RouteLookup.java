package aisafe.routes.infrastructure;

import aisafe.routes.application.ViewRouteForServicesUseCase;
import aisafe.routes.application.dtos.RouteForServicesResponse;
import aisafe.shared.application.PeerQueries;
import aisafe.shared.domain.NotFoundException;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;

/**
 * Contract C2 for what does not come over HTTP (RabbitMQ and gRPC): the route from this replica's write
 * model, or from a peer's when another replica holds it. Over HTTP, {@code PeerForwardingAdvice} asks the
 * peers instead.
 */
@Component
public class RouteLookup {

    private final ViewRouteForServicesUseCase viewRoute;
    private final PeerQueries peers;

    public RouteLookup(ViewRouteForServicesUseCase viewRoute, PeerQueries peers) {
        this.viewRoute = viewRoute;
        this.peers = peers;
    }

    /** @throws NotFoundException if no replica that answered has the route */
    public RouteForServicesResponse find(String origin, String destination) {
        String from = origin.trim().toUpperCase();
        String to = destination.trim().toUpperCase();
        try {
            return viewRoute.execute(from, to);
        } catch (NotFoundException notHere) {
            return peers.fetchFirst("/internal/routes/" + segment(from) + "/" + segment(to),
                    RouteForServicesResponse.class).orElseThrow(() -> notHere);
        }
    }

    private static String segment(String value) {
        return UriUtils.encodePathSegment(value, StandardCharsets.UTF_8);
    }
}
