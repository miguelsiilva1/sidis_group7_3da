package aisafe.shared.infrastructure.observability;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationPredicate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Keeps Jaeger focused on real client and inter-service requests (including SFO Sagas and AMQP
 * commands) by dropping high-frequency idle observations: health/readiness probes, Prometheus
 * scrapes, mirror-sync GET polling, periodic background tasks, and the Spring Security spans
 * attached to those noisy HTTP requests.
 */
@Configuration
public class NoiseFilteringObservationConfig {

    @Bean
    ObservationPredicate filterNoisyObservations() {
        return (name, context) -> !isNoisy(name, context);
    }

    static boolean isNoisy(String name, Observation.Context context) {
        if (name != null && (name.startsWith("tasks.scheduled") || name.startsWith("spring.scheduling"))) {
            return true;
        }
        if (context instanceof ServerRequestObservationContext serverContext
                && serverContext.getCarrier() != null) {
            if (isNoisyRequest(serverContext.getCarrier().getMethod(), serverContext.getCarrier().getRequestURI())) {
                return true;
            }
        }
        if (name != null && name.startsWith("spring.security.")) {
            RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
            if (attrs instanceof ServletRequestAttributes servletAttrs) {
                var req = servletAttrs.getRequest();
                if (isNoisyRequest(req.getMethod(), req.getRequestURI())) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean isNoisyRequest(String method, String uri) {
        if (uri == null) {
            return false;
        }
        if (uri.equals("/readyz") || uri.startsWith("/actuator")) {
            return true;
        }
        return "GET".equalsIgnoreCase(method) && uri.startsWith("/internal/replicas/");
    }
}
