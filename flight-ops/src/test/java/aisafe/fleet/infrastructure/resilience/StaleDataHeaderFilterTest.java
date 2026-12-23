package aisafe.fleet.infrastructure.resilience;

import aisafe.fleet.domain.FleetUnavailableException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StaleDataHeaderFilterTest {

    private static AirportsRoutesResilience openCircuitResilience() {
        AirportsRoutesResilience r = new AirportsRoutesResilience(1, 5, 2.0, 0.0, 50.0f, 17, 17, 30, 950, 10, 50);
        for (int i = 0; i < 17; i++) {
            assertThrows(FleetUnavailableException.class, () -> r.execute(() -> {
                throw new FleetUnavailableException("down");
            }));
        }
        assertTrue(r.isCircuitOpen());
        return r;
    }

    @Test
    void getAddsStaleHeadersWhenCircuitIsOpen() throws Exception {
        StaleDataHeaderFilter filter = new StaleDataHeaderFilter(openCircuitResilience());
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/flights");
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(req, res, new MockFilterChain());

        assertEquals(200, res.getStatus());
        assertEquals("true", res.getHeader(StaleDataHeaderFilter.STALE_HEADER));
        assertEquals("airports-routes", res.getHeader(StaleDataHeaderFilter.STALE_SOURCE_HEADER));
        assertEquals(StaleDataHeaderFilter.STALE_WARNING, res.getHeader(HttpHeaders.WARNING));
    }

    @Test
    void postNewSagaRefusedWith503WhenCircuitIsOpen() throws Exception {
        StaleDataHeaderFilter filter = new StaleDataHeaderFilter(openCircuitResilience());
        for (String path : new String[]{"/api/flights", "/api/v2/flights", "/api/v3/flights"}) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", path);
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, new MockFilterChain());
            assertEquals(503, res.getStatus(), "Expected 503 for " + path);
            assertEquals("30", res.getHeader(HttpHeaders.RETRY_AFTER));
        }
    }

    @Test
    void getHasNoStaleHeadersWhenCircuitIsClosed() throws Exception {
        AirportsRoutesResilience r = new AirportsRoutesResilience(1, 5, 2.0, 0.0, 50.0f, 17, 17, 30, 950, 10, 50);
        StaleDataHeaderFilter filter = new StaleDataHeaderFilter(r);
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/flights");
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(req, res, new MockFilterChain());

        assertEquals(200, res.getStatus());
        assertNull(res.getHeader(StaleDataHeaderFilter.STALE_HEADER));
    }
}
