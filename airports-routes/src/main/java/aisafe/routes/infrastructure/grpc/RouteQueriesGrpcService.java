package aisafe.routes.infrastructure.grpc;

import aisafe.grpc.routes.v1.GetRouteRequest;
import aisafe.grpc.routes.v1.Route;
import aisafe.grpc.routes.v1.RouteQueriesGrpc;
import aisafe.grpc.routes.v1.RouteStatus;
import aisafe.routes.application.dtos.RouteForServicesResponse;
import aisafe.routes.infrastructure.RouteLookup;
import aisafe.shared.domain.DomainException;
import aisafe.shared.domain.NotFoundException;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Contract C2 over gRPC ({@code route_queries.proto} in the module grpc-contracts): the same answer as
 * {@code GET /internal/routes/{origin}/{destination}}. Who may call it is checked before, in
 * {@link ServiceCallInterceptor}.
 */
@Component
public class RouteQueriesGrpcService extends RouteQueriesGrpc.RouteQueriesImplBase {

    private static final Logger log = LoggerFactory.getLogger(RouteQueriesGrpcService.class);

    private final RouteLookup routes;

    public RouteQueriesGrpcService(RouteLookup routes) {
        this.routes = routes;
    }

    @Override
    public void getRoute(GetRouteRequest request, StreamObserver<Route> answer) {
        Route route;
        try {
            route = toMessage(routes.find(request.getOriginIataCode(), request.getDestinationIataCode()));
        } catch (NotFoundException e) {
            answer.onError(Status.NOT_FOUND.withDescription(e.getMessage()).asRuntimeException());
            return;
        } catch (DomainException | IllegalArgumentException e) {
            answer.onError(Status.INVALID_ARGUMENT.withDescription(e.getMessage()).asRuntimeException());
            return;
        } catch (RuntimeException e) {
            // Without the details: they are of this service, and are in its log
            log.error("gRPC GetRoute {}-{} failed", request.getOriginIataCode(), request.getDestinationIataCode(), e);
            answer.onError(Status.INTERNAL.withDescription("The route could not be read").asRuntimeException());
            return;
        }
        answer.onNext(route);
        answer.onCompleted();
    }

    static Route toMessage(RouteForServicesResponse route) {
        Route.Builder message = Route.newBuilder()
                .setOriginIataCode(route.originIataCode())
                .setDestinationIataCode(route.destinationIataCode())
                .setStatus(toMessage(route.status()));
        if (route.estimatedFlightTime() != null) {
            message.setEstimatedFlightTime(route.estimatedFlightTime());
        }
        if (route.minimumCapacity() != null) {
            message.setMinimumCapacity(route.minimumCapacity());
        }
        if (route.minimumRange() != null) {
            message.setMinimumRange(route.minimumRange());
        }
        if (route.distanceKm() != null) {
            message.setDistanceKm(route.distanceKm());
        }
        return message.build();
    }

    private static RouteStatus toMessage(aisafe.routes.domain.RouteStatus status) {
        return switch (status) {
            case ACTIVE -> RouteStatus.ROUTE_STATUS_ACTIVE;
            case INACTIVE -> RouteStatus.ROUTE_STATUS_INACTIVE;
            case SUSPENDED -> RouteStatus.ROUTE_STATUS_SUSPENDED;
            case null -> RouteStatus.ROUTE_STATUS_UNSPECIFIED;
        };
    }
}
