package aisafe.fleet.infrastructure.resilience;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Graceful degradation indicator (WP3): marks read ({@code GET}) responses with
 * {@code X-Data-Stale: true} whenever {@code airports-routes} is unreachable (circuit breaker OPEN)
 * or a cached last-known route value was served during the request.
 */
public class StaleDataHeaderFilter extends OncePerRequestFilter {

    public static final String STALE_HEADER = "X-Data-Stale";
    public static final String STALE_SOURCE_HEADER = "X-Stale-Source";

    private final AirportsRoutesResilience resilience;

    public StaleDataHeaderFilter(AirportsRoutesResilience resilience) {
        this.resilience = resilience;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        resilience.clearStaleFlag();
        try {
            if ("GET".equalsIgnoreCase(request.getMethod()) && resilience.isCircuitOpen()) {
                response.setHeader(STALE_HEADER, "true");
                response.setHeader(STALE_SOURCE_HEADER, "airports-routes");
            }
            filterChain.doFilter(request, response);
            if ("GET".equalsIgnoreCase(request.getMethod()) && resilience.consumeStaleFlag()) {
                response.setHeader(STALE_HEADER, "true");
                response.setHeader(STALE_SOURCE_HEADER, "airports-routes");
            }
        } finally {
            resilience.clearStaleFlag();
        }
    }
}
