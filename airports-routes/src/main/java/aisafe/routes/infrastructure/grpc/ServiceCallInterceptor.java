package aisafe.routes.infrastructure.grpc;

import aisafe.shared.infrastructure.security.JwtTokenValidator;
import aisafe.shared.infrastructure.security.TokenNotVerifiableException;
import io.grpc.ForwardingServerCall;
import io.grpc.ForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * What the filters do for an internal HTTP route, for a gRPC call: the token is validated, only
 * flight-ops may call (its own token, as {@code ServiceAccess.only} asks over HTTP), the correlation id goes
 * to the log lines, and the call is written to the audit trail, also when it is refused.
 */
@Component
public class ServiceCallInterceptor implements ServerInterceptor {

    static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);
    static final Metadata.Key<String> CORRELATION_ID = Metadata.Key.of("x-correlation-id", Metadata.ASCII_STRING_MARSHALLER);

    /** Client Credentials: {@code service:flight-ops}; an HMAC token of a replica: {@code service:flight-ops-0}. */
    private static final Pattern CALLER = Pattern.compile("service:flight-ops(-\\d+)?");
    private static final String BEARER = "Bearer ";
    private static final Logger AUDIT = LoggerFactory.getLogger("AUDIT");

    private final JwtTokenValidator tokens;
    private final ObjectMapper objectMapper;
    private final String nodeId;

    public ServiceCallInterceptor(JwtTokenValidator tokens, ObjectMapper objectMapper,
                                  @Value("${aisafe.node.id:local}") String nodeId) {
        this.tokens = tokens;
        this.objectMapper = objectMapper;
        this.nodeId = nodeId;
    }

    @Override
    public <Q, A> ServerCall.Listener<Q> interceptCall(ServerCall<Q, A> call, Metadata headers, ServerCallHandler<Q, A> next) {
        long start = System.currentTimeMillis();
        String correlationId = headers.get(CORRELATION_ID);
        Caller caller = Caller.UNKNOWN;
        Status refusal;
        try {
            caller = callerOf(headers.get(AUTHORIZATION));
            refusal = refusalOf(caller);
        } catch (TokenNotVerifiableException e) {
            // Not the fault of the caller: it can try again
            refusal = Status.UNAVAILABLE.withDescription("The token cannot be checked now, try again");
        }
        Caller who = caller;
        ServerCall<Q, A> audited = new ForwardingServerCall.SimpleForwardingServerCall<>(call) {
            @Override
            public void close(Status status, Metadata trailers) {
                audit(who, call.getMethodDescriptor().getFullMethodName(), status, correlationId, System.currentTimeMillis() - start);
                super.close(status, trailers);
            }
        };
        if (refusal != null) {
            audited.close(refusal, new Metadata());
            return new ServerCall.Listener<>() {
            };
        }
        return new ForwardingServerCallListener.SimpleForwardingServerCallListener<>(next.startCall(audited, headers)) {
            /** A unary call runs here, once its request has arrived. */
            @Override
            public void onHalfClose() {
                try (MDC.MDCCloseable node = MDC.putCloseable("nodeId", nodeId);
                     MDC.MDCCloseable correlation = MDC.putCloseable("correlationId", correlationId)) {
                    super.onHalfClose();
                }
            }
        };
    }

    private Caller callerOf(String authorization) {
        if (authorization == null || !authorization.startsWith(BEARER)) {
            return Caller.UNKNOWN;
        }
        String token = authorization.substring(BEARER.length());
        return tokens.isTokenValid(token) ? new Caller(tokens.extractSubject(token), tokens.extractRoles(token)) : Caller.UNKNOWN;
    }

    private static Status refusalOf(Caller caller) {
        if (caller.name() == null) {
            return Status.UNAUTHENTICATED.withDescription("A valid token is needed");
        }
        return caller.roles().contains("SERVICE") && CALLER.matcher(caller.name()).matches() ? null
                : Status.PERMISSION_DENIED.withDescription("Only flight-ops may call this");
    }

    /** The same line as the HTTP requests and the commands, with the gRPC status code in the status. */
    private void audit(Caller caller, String method, Status status, String correlationId, long millis) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("time", Instant.now().toString());
        line.put("user", caller.name());
        line.put("roles", caller.roles());
        line.put("method", "GRPC");
        line.put("path", method);
        line.put("status", status.getCode().name());
        line.put("node", nodeId);
        line.put("correlationId", correlationId);
        line.put("forwardedBy", null);
        line.put("ms", millis);
        AUDIT.info(objectMapper.writeValueAsString(line));
    }

    private record Caller(String name, List<String> roles) {
        static final Caller UNKNOWN = new Caller(null, List.of());
    }
}
