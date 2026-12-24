package aisafe.shared.infrastructure.observability;

import io.micrometer.observation.Observation;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NoiseFilteringObservationConfigTest {

    @Test
    void filtersScheduledTasksAndProbesButKeepsRealRequestsAndAmqp() {
        assertTrue(NoiseFilteringObservationConfig.isNoisy("tasks.scheduled.execution", new Observation.Context()));
        assertTrue(NoiseFilteringObservationConfig.isNoisy("spring.scheduling.task", new Observation.Context()));

        assertTrue(NoiseFilteringObservationConfig.isNoisy("http.server.requests", serverCtx("/readyz")));
        assertTrue(NoiseFilteringObservationConfig.isNoisy("http.server.requests", serverCtx("/actuator/health")));
        assertTrue(NoiseFilteringObservationConfig.isNoisy("http.server.requests", serverCtx("/actuator/prometheus")));

        assertFalse(NoiseFilteringObservationConfig.isNoisy("http.server.requests", serverCtx("/api/v3/flights")));
        assertFalse(NoiseFilteringObservationConfig.isNoisy("http.server.requests", serverCtx("/api/aircrafts/CS-TKA")));
        assertFalse(NoiseFilteringObservationConfig.isNoisy("rabbit.template", new Observation.Context()));
    }

    private static ServerRequestObservationContext serverCtx(String uri) {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", uri);
        req.setRequestURI(uri);
        return new ServerRequestObservationContext(req, new MockHttpServletResponse());
    }
}
