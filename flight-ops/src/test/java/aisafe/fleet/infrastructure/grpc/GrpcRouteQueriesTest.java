package aisafe.fleet.infrastructure.grpc;

import aisafe.fleet.domain.FleetUnavailableException;
import aisafe.fleet.domain.RouteInfo;
import aisafe.grpc.routes.v1.GetRouteRequest;
import aisafe.grpc.routes.v1.Route;
import aisafe.grpc.routes.v1.RouteQueriesGrpc;
import aisafe.shared.infrastructure.security.ServiceTokenException;
import aisafe.shared.infrastructure.security.ServiceTokens;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.MDC;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GrpcRouteQueriesTest {

    private final ServiceTokens tokens = mock(ServiceTokens.class);
    private final AtomicReference<Metadata> headers = new AtomicReference<>();
    private Consumer<StreamObserver<Route>> server = answer -> { };
    private Server running;
    private ManagedChannel channel;

    @BeforeEach
    void start() throws Exception {
        when(tokens.current()).thenReturn("the-token");
        String name = InProcessServerBuilder.generateName();
        running = InProcessServerBuilder.forName(name).directExecutor()
                .addService(new RouteQueriesGrpc.RouteQueriesImplBase() {
                    @Override
                    public void getRoute(GetRouteRequest request, StreamObserver<Route> answer) {
                        server.accept(answer);
                    }
                })
                .intercept(new ServerInterceptor() {
                    @Override
                    public <Q, A> ServerCall.Listener<Q> interceptCall(ServerCall<Q, A> call, Metadata h, ServerCallHandler<Q, A> next) {
                        headers.set(h);
                        return next.startCall(call, h);
                    }
                }).build().start();
        channel = InProcessChannelBuilder.forName(name).directExecutor().build();
    }

    @AfterEach
    void stop() {
        MDC.clear();
        channel.shutdownNow();
        running.shutdownNow();
    }

    private GrpcRouteQueries routes(long deadlineMs) {
        return new GrpcRouteQueries(channel, tokens, deadlineMs);
    }

    @Test
    void ensureTheTokenAndTheCorrelationIdGoWithTheCall() {
        server = answer -> {
            answer.onNext(Route.newBuilder().setOriginIataCode("OPO").setDestinationIataCode("LIS").build());
            answer.onCompleted();
        };
        MDC.put("correlationId", "corr-1");

        routes(950).find("OPO", "LIS");

        assertEquals("Bearer the-token", headers.get().get(GrpcRouteQueries.AUTHORIZATION));
        assertEquals("corr-1", headers.get().get(GrpcRouteQueries.CORRELATION_ID));
    }

    @Test
    void ensureWhatWasNotGivenIsNullAndAnUnknownStatusIsNotActive() {
        assertEquals(new RouteInfo("OPO", "LIS", "UNKNOWN", null, null, null, null), GrpcRouteQueries.toRouteInfo(
                Route.newBuilder().setOriginIataCode("OPO").setDestinationIataCode("LIS").setStatusValue(99).build()));
        assertEquals("UNKNOWN", GrpcRouteQueries.toRouteInfo(Route.getDefaultInstance()).status());
    }

    @ParameterizedTest
    @EnumSource(value = Status.Code.class, names = {"OK", "NOT_FOUND", "INVALID_ARGUMENT"}, mode = EnumSource.Mode.EXCLUDE)
    void ensureEveryOtherFailureIsUnavailable(Status.Code code) {
        server = answer -> answer.onError(code.toStatus().asRuntimeException());
        assertThrows(FleetUnavailableException.class, () -> routes(950).find("OPO", "LIS"));
    }

    @Test
    void ensureNoAnswerIsGivenUpAtTheDeadline() {
        server = answer -> { };   // never answers
        long start = System.nanoTime();
        assertThrows(FleetUnavailableException.class, () -> routes(200).find("OPO", "LIS"));
        assertTrue((System.nanoTime() - start) / 1_000_000 < 2_000);
    }

    @Test
    void ensureNoServiceTokenIsUnavailable() {
        when(tokens.current()).thenThrow(new ServiceTokenException("no token", null));
        assertThrows(FleetUnavailableException.class, () -> routes(950).find("OPO", "LIS"));
    }
}
