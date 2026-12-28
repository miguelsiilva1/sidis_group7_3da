package aisafe.contracts;

import aisafe.airports.domain.IataCode;
import aisafe.grpc.routes.v1.GetRouteRequest;
import aisafe.grpc.routes.v1.Route;
import aisafe.grpc.routes.v1.RouteQueriesGrpc;
import aisafe.routes.domain.RouteRepository;
import aisafe.routes.domain.RouteStatus;
import aisafe.routes.infrastructure.grpc.GrpcServer;
import aisafe.shared.infrastructure.security.ServiceTokens;
import com.google.protobuf.util.JsonFormat;
import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * This service, with its gRPC port open as in production, answers flight-ops as the contract in
 * {@code pacts/grpc/} says ({@code RouteQueriesGrpcContractTest} of flight-ops writes it). The requests are sent
 * from the bytes in the contract. Also that only flight-ops may call.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "aisafe.grpc.server.enabled=true", "aisafe.grpc.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:grpc-contract",
        "aisafe.slot-store.url=jdbc:h2:mem:grpc-contract-slots;MODE=PostgreSQL;DB_CLOSE_DELAY=-1"})
class FlightOpsGrpcContractTest {

    private static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);
    private static final Path CONTRACT = Path.of("../pacts/grpc/flight-ops-airports-routes.json");

    @Autowired private GrpcServer server;
    @Autowired private RouteRepository routes;
    @Value("${security.jwt.secret}") private String secret;
    private ManagedChannel channel;

    @BeforeEach
    void connect() {
        channel = Grpc.newChannelBuilder("localhost:" + server.port(), InsecureChannelCredentials.create()).build();
    }

    @AfterEach
    void disconnect() throws InterruptedException {
        channel.shutdownNow().awaitTermination(2, TimeUnit.SECONDS);
    }

    @TestFactory
    Stream<DynamicTest> answersAsAgreed() {
        JsonNode contract = JsonMapper.shared().readTree(CONTRACT.toFile());
        assertEquals(RouteQueriesGrpc.getGetRouteMethod().getFullMethodName(), contract.get("method").asString());
        List<String> anyValue = contract.get("anyValue").valueStream().map(JsonNode::asString).toList();
        List<JsonNode> interactions = StreamSupport.stream(contract.get("interactions").spliterator(), false).toList();
        assertFalse(interactions.isEmpty());
        return interactions.stream().map(agreed -> DynamicTest.dynamicTest(agreed.get("description").asString(),
                () -> verify(agreed, anyValue)));
    }

    private void verify(JsonNode agreed, List<String> anyValue) throws Exception {
        if (agreed.has("providerState")) {
            prepare(agreed.get("providerState").asString());
        }
        JsonNode request = agreed.get("request");
        GetRouteRequest message = GetRouteRequest.parseFrom(Base64.getDecoder().decode(request.get("wire").asString()));
        assertEquals(request.get("message"), json(message), "the bytes of the request mean something else here");

        JsonNode response = agreed.get("response");
        if (!"OK".equals(response.get("status").asString())) {
            assertEquals(response.get("status").asString(), statusOf(message, "flight-ops-0"));
            return;
        }
        Route agreedAnswer = Route.parseFrom(Base64.getDecoder().decode(response.get("wire").asString()));
        assertEquals(response.get("message"), json(agreedAnswer), "the bytes of the answer mean something else here");
        JsonNode answer = json(as("flight-ops-0").getRoute(message));
        for (var field : response.get("message").properties()) {
            assertTrue(answer.has(field.getKey()), field.getKey() + " is missing in " + answer);
            if (!anyValue.contains(field.getKey())) {
                assertEquals(field.getValue(), answer.get(field.getKey()), field.getKey());
            }
        }
    }

    private void prepare(String state) {
        switch (state) {
            case "the route OPO-LIS is active" -> assertEquals(RouteStatus.ACTIVE,
                    routes.findByOriginAndDestination(new IataCode("OPO"), new IataCode("LIS")).orElseThrow().getStatus());
            case "there is no route OPO-CDG" -> assertFalse(
                    routes.existsByOriginAndDestination(new IataCode("OPO"), new IataCode("CDG")));
            case "the route OPO-MAD is not active" -> {
                var route = routes.findByOriginAndDestination(new IataCode("OPO"), new IataCode("MAD")).orElseThrow();
                route.changeStatus(RouteStatus.INACTIVE);
                routes.save(route);
            }
            default -> throw new IllegalArgumentException("State not known here: " + state);
        }
    }

    private static final GetRouteRequest OPO_LIS = GetRouteRequest.newBuilder()
            .setOriginIataCode("OPO").setDestinationIataCode("LIS").build();

    @Test
    void ensureACallWithoutAValidTokenIsRefused() {
        assertEquals("UNAUTHENTICATED", assertThrows(StatusRuntimeException.class,
                () -> RouteQueriesGrpc.newBlockingStub(channel).getRoute(OPO_LIS)).getStatus().getCode().name());
        assertEquals("UNAUTHENTICATED", assertThrows(StatusRuntimeException.class,
                () -> withToken("not-a-token").getRoute(OPO_LIS)).getStatus().getCode().name());
    }

    @Test
    void ensureAnotherServiceIsRefused() {
        assertEquals("PERMISSION_DENIED", statusOf(OPO_LIS, "aircraft-maintenance-0"));
        assertEquals("PERMISSION_DENIED", statusOf(OPO_LIS, "flight-ops-0-x"));
    }

    private RouteQueriesGrpc.RouteQueriesBlockingStub as(String node) {
        return withToken(new ServiceTokens(secret, node).current());
    }

    private RouteQueriesGrpc.RouteQueriesBlockingStub withToken(String token) {
        Metadata headers = new Metadata();
        headers.put(AUTHORIZATION, "Bearer " + token);
        return RouteQueriesGrpc.newBlockingStub(channel).withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
    }

    private String statusOf(GetRouteRequest message, String node) {
        return assertThrows(StatusRuntimeException.class, () -> as(node).getRoute(message)).getStatus().getCode().name();
    }

    private static JsonNode json(com.google.protobuf.Message message) throws Exception {
        return JsonMapper.shared().readTree(JsonFormat.printer().print(message));
    }
}
