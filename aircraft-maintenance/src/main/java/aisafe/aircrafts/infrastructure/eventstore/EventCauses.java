package aisafe.aircrafts.infrastructure.eventstore;

import org.slf4j.MDC;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * Who causes the events being appended, for the audit trail: the principal of the request's JWT.
 * A call of another service (its token's principal is {@code service:<name>}) is recorded with
 * that service in {@code via}. Work no request asked for (the sample data) is {@code system}.
 */
@Component
public class EventCauses {

    static final String SYSTEM = "system";
    private static final String SERVICE_PREFIX = "service:";

    public record Cause(String principal, String via, String correlationId) {
    }

    public Cause current() {
        String correlationId = MDC.get("correlationId");
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            return new Cause(SYSTEM, null, correlationId);
        }
        String name = authentication.getName();
        String via = name.startsWith(SERVICE_PREFIX) ? name.substring(SERVICE_PREFIX.length()) : null;
        return new Cause(name, via, correlationId);
    }
}
