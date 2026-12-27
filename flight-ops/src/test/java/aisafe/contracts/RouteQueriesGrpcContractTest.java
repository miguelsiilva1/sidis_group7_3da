package aisafe.contracts;

import aisafe.fleet.domain.RouteInfo;
import aisafe.fleet.infrastructure.grpc.GrpcRouteQueries;
import aisafe.grpc.routes.v1.GetRouteRequest;
import aisafe.grpc.routes.v1.Route;
import aisafe.grpc.routes.v1.RouteQueriesGrpc;
import aisafe.grpc.routes.v1.RouteStatus;
import aisafe.shared.infrastructure.security.ServiceTokens;
import com.google.protobuf.util.JsonFormat;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * What flight-ops expects from the gRPC service of airports-routes (contract C2, {@code route_queries.proto}).
 * Each interaction runs the real {@link GrpcRouteQueries} against a server that answers as agreed; the
 * contract is written to {@code pacts/grpc/}, which airports-routes then verifies with its real code
 * ({@code FlightOpsGrpcContractTest}).
 *
 * <p>It is the consumer-driven idea of Pact without its plugin for Protocol Buffers, which is a program
 * downloaded from GitHub when the tests run. Each request is written also in its bytes ({@code wire}), so that
 * a field that changes number breaks the contract, not only one that changes name.</p>
 */
class RouteQueriesGrpcContractTest {

    private static final String SECRET = "dW5pdC10ZXN0cy1vbmx5LW5vdC1hLXJlYWwtc2VjcmV0LTAxMjM0NTY3ODk=";
    private static final Path CONTRACT = Path.of("../pacts/grpc/flight-ops-airports-routes.json");
    /** Agreed that they are there, not which value they have: it depends on the data. */
    private static final List<String> ANY_VALUE = List.of("estimatedFlightTime", "minimumCapacity", "minimumRange", "distanceKm");

    record Interaction(String description, String state, GetRouteRequest request, Status.Code status, Route answer,
                       RouteInfo understoodAs) {
        @Override
        public String toString() {
            return description;
        }
    }

    static List<Interaction> interactions() {
        return List.of(
                new Interaction("a query for an active route", "the route OPO-LIS is active", route("OPO", "LIS"),
                        Status.Code.OK, answer("OPO", "LIS", RouteStatus.ROUTE_STATUS_ACTIVE, 45, 100, 280.0, 277.0),
                        new RouteInfo("OPO", "LIS", "ACTIVE", 45, 100, 280.0, 277.0)),
                new Interaction("a query for a route that is not active", "the route OPO-MAD is not active", route("OPO", "MAD"),
                        Status.Code.OK, answer("OPO", "MAD", RouteStatus.ROUTE_STATUS_INACTIVE, 90, 100, 850.0, 437.0),
                        new RouteInfo("OPO", "MAD", "INACTIVE", 90, 100, 850.0, 437.0)),
                new Interaction("a query for a route that does not exist", "there is no route OPO-CDG", route("OPO", "CDG"),
                        Status.Code.NOT_FOUND, null, null),
                new Interaction("a query with a code that is not an IATA code", null, route("OPO", "NOWHERE"),
                        Status.Code.INVALID_ARGUMENT, null, null));
    }

    @ParameterizedTest
    @MethodSource("interactions")
    void understandsTheAnswer(Interaction agreed) throws Exception {
        AtomicReference<GetRouteRequest> received = new AtomicReference<>();
        String name = InProcessServerBuilder.generateName();
        Server server = InProcessServerBuilder.forName(name).directExecutor().addService(new RouteQueriesGrpc.RouteQueriesImplBase() {
            @Override
            public void getRoute(GetRouteRequest request, StreamObserver<Route> answer) {
                received.set(request);
                if (agreed.status() != Status.Code.OK) {
                    answer.onError(agreed.status().toStatus().asRuntimeException());
                    return;
                }
                answer.onNext(agreed.answer());
                answer.onCompleted();
            }
        }).build().start();
        ManagedChannel channel = InProcessChannelBuilder.forName(name).directExecutor().build();
        try {
            GrpcRouteQueries routes = new GrpcRouteQueries(channel, new ServiceTokens(SECRET, "flight-ops-0"), 950);
            assertEquals(Optional.ofNullable(agreed.understoodAs()),
                    routes.find(agreed.request().getOriginIataCode(), agreed.request().getDestinationIataCode()));
            assertEquals(agreed.request(), received.get());
        } finally {
            channel.shutdownNow().awaitTermination(1, TimeUnit.SECONDS);
            server.shutdownNow();
        }
    }

    /** Written whole and always the same, so that the CI can tell whether it is the one in the repository. */
    @Test
    void writesTheContract() throws Exception {
        JsonMapper json = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();
        JsonFormat.Printer messages = JsonFormat.printer();
        ObjectNode contract = json.createObjectNode();
        contract.put("consumer", "flight-ops");
        contract.put("provider", "airports-routes");
        contract.put("method", RouteQueriesGrpc.getGetRouteMethod().getFullMethodName());
        ArrayNode anyValue = contract.putArray("anyValue");
        ANY_VALUE.forEach(anyValue::add);
        ArrayNode all = contract.putArray("interactions");
        for (Interaction agreed : interactions()) {
            ObjectNode node = all.addObject();
            node.put("description", agreed.description());
            if (agreed.state() != null) {
                node.put("providerState", agreed.state());
            }
            ObjectNode request = node.putObject("request");
            request.set("message", json.readTree(messages.print(agreed.request())));
            request.put("wire", Base64.getEncoder().encodeToString(agreed.request().toByteArray()));
            ObjectNode response = node.putObject("response");
            response.put("status", agreed.status().name());
            if (agreed.answer() != null) {
                response.set("message", json.readTree(messages.print(agreed.answer())));
                response.put("wire", Base64.getEncoder().encodeToString(agreed.answer().toByteArray()));
            }
        }
        Files.createDirectories(CONTRACT.getParent());
        Files.writeString(CONTRACT, json.writeValueAsString(contract).replace("\r\n", "\n") + "\n");
    }

    private static GetRouteRequest route(String origin, String destination) {
        return GetRouteRequest.newBuilder().setOriginIataCode(origin).setDestinationIataCode(destination).build();
    }

    private static Route answer(String origin, String destination, RouteStatus status, int time, int capacity, double range, double km) {
        return Route.newBuilder().setOriginIataCode(origin).setDestinationIataCode(destination).setStatus(status)
                .setEstimatedFlightTime(time).setMinimumCapacity(capacity).setMinimumRange(range).setDistanceKm(km).build();
    }
}
