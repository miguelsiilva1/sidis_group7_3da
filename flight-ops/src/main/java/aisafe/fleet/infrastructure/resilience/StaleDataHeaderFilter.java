package aisafe.fleet.infrastructure.resilience;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Graceful degradation filter (WP3) when {@code airports-routes} is unavailable:
 * <ul>
 *   <li>Query side ({@code GET}): keeps answering with last-known data, marked with
 *       {@code X-Data-Stale: true}, {@code X-Stale-Source: airports-routes} and RFC {@code Warning: 110}.</li>
 *   <li>Command side ({@code POST /api/flights}, {@code POST /api/v2/flights}, {@code POST /api/v3/flights}):
 *       refuses new SFO Sagas with HTTP {@code 503 Service Unavailable} and {@code Retry-After}.</li>
 * </ul>
 */
public class StaleDataHeaderFilter extends OncePerRequestFilter {

    public static final String STALE_HEADER = "X-Data-Stale";
    public static final String STALE_SOURCE_HEADER = "X-Stale-Source";
    public static final String STALE_WARNING = "110 - \"Response is Stale\"";

    private final AirportsRoutesResilience resilience;

    public StaleDataHeaderFilter(AirportsRoutesResilience resilience) {
        this.resilience = resilience;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        resilience.clearStaleFlag();
        boolean isGet = "GET".equalsIgnoreCase(request.getMethod());
        resilience.setReadRequest(isGet);
        try {
            if (isNewSagaCommand(request) && resilience.isCircuitOpen()) {
                response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
                response.setHeader(HttpHeaders.RETRY_AFTER, "30");
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.getWriter().write("{\"error\":\"airports-routes is unavailable; new SFO Sagas are temporarily refused.\"}");
                return;
            }
            if (isGet && resilience.isCircuitOpen()) {
                markStale(response);
            }
            filterChain.doFilter(request, response);
            if (isGet && resilience.consumeStaleFlag() && !response.isCommitted()) {
                markStale(response);
            }
        } finally {
            resilience.clearStaleFlag();
        }
    }

    private static boolean isNewSagaCommand(HttpServletRequest request) {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            return false;
        }
        String path = request.getRequestURI();
        return "/api/flights".equals(path) || "/api/v2/flights".equals(path) || "/api/v3/flights".equals(path);
    }

    private static void markStale(HttpServletResponse response) {
        response.setHeader(STALE_HEADER, "true");
        response.setHeader(STALE_SOURCE_HEADER, "airports-routes");
        response.setHeader(HttpHeaders.WARNING, STALE_WARNING);
    }
}
