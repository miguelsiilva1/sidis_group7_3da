package aisafe.shared.infrastructure.observability;

import io.micrometer.observation.ObservationPredicate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.observation.ServerRequestObservationContext;

/**
 * Keeps Jaeger focused on real client and inter-service requests (including SFO Sagas and AMQP
 * commands) by dropping high-frequency idle observations: health/readiness probes, Prometheus
 * scrapes, and periodic background tasks (outbox, event relay, mirror sync, reconciler).
 */
@Configuration
public class NoiseFilteringObservationConfig {

    @Bean
    ObservationPredicate filterNoisyObservations() {
        return (name, context) -> !isNoisy(name, context);
    }

    static boolean isNoisy(String name, io.micrometer.observation.Observation.Context context) {
        if (name != null && (name.startsWith("tasks.scheduled") || name.startsWith("spring.scheduling"))) {
            return true;
        }
        if (context instanceof ServerRequestObservationContext serverContext
                && serverContext.getCarrier() != null) {
            String uri = serverContext.getCarrier().getRequestURI();
            if (uri != null && (uri.equals("/readyz") || uri.startsWith("/actuator"))) {
                return true;
            }
        }
        return false;
    }
}
