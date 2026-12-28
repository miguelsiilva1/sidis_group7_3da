package aisafe.shared.infrastructure.observability;

import io.micrometer.observation.Observation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NoiseFilteringObservationConfigTest {

    @AfterEach
    void clearRequestContext() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void filtersScheduledTasksProbesMirrorPollsAndTheirSecuritySpans() {
        assertTrue(NoiseFilteringObservationConfig.isNoisy("tasks.scheduled.execution", new Observation.Context()));
        assertTrue(NoiseFilteringObservationConfig.isNoisy("spring.scheduling.task", new Observation.Context()));

        assertTrue(NoiseFilteringObservationConfig.isNoisy("http.server.requests", serverCtx("GET", "/readyz")));
        assertTrue(NoiseFilteringObservationConfig.isNoisy("http.server.requests", serverCtx("GET", "/actuator/health")));
        assertTrue(NoiseFilteringObservationConfig.isNoisy("http.server.requests", serverCtx("GET", "/actuator/prometheus")));
        assertTrue(NoiseFilteringObservationConfig.isNoisy("http.server.requests", serverCtx("GET", "/internal/replicas/flights")));

        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest("GET", "/readyz")));
        assertTrue(NoiseFilteringObservationConfig.isNoisy("spring.security.filterchains", new Observation.Context()));
        assertTrue(NoiseFilteringObservationConfig.isNoisy("spring.security.authorizations", new Observation.Context()));

        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest("GET", "/api/v3/flights")));
        assertFalse(NoiseFilteringObservationConfig.isNoisy("spring.security.filterchains", new Observation.Context()));

        assertFalse(NoiseFilteringObservationConfig.isNoisy("http.server.requests", serverCtx("PUT", "/internal/replicas/flights")));
        assertFalse(NoiseFilteringObservationConfig.isNoisy("http.server.requests", serverCtx("POST", "/api/v3/flights")));
        assertFalse(NoiseFilteringObservationConfig.isNoisy("http.server.requests", serverCtx("GET", "/api/aircrafts/CS-TKA")));
        assertFalse(NoiseFilteringObservationConfig.isNoisy("rabbit.template", new Observation.Context()));
    }

    private static ServerRequestObservationContext serverCtx(String method, String uri) {
        MockHttpServletRequest req = new MockHttpServletRequest(method, uri);
        req.setRequestURI(uri);
        return new ServerRequestObservationContext(req, new MockHttpServletResponse());
    }
}
