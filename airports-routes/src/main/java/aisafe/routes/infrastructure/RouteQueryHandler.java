package aisafe.routes.infrastructure;

import aisafe.routes.application.dtos.RouteForServicesResponse;
import aisafe.shared.infrastructure.messaging.CommandHandler;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Contract C2 over RabbitMQ ({@value #TYPE}, {@code {"origin": "LIS", "destination": "OPO"}}), for
 * flight-ops when its copy of the routes does not have one yet. Answered from the write model, as
 * over HTTP: this replica's, or a peer's when another replica holds the route ({@link RouteLookup}).
 */
@Component
public class RouteQueryHandler implements CommandHandler {

    public static final String TYPE = "route.get";

    private final RouteLookup routes;

    public RouteQueryHandler(RouteLookup routes) {
        this.routes = routes;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public RouteForServicesResponse handle(JsonNode payload) {
        return routes.find(payload.get("origin").asString(), payload.get("destination").asString());
    }
}
