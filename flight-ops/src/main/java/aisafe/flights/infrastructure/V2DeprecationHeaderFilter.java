package aisafe.flights.infrastructure;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Adds RFC 9745 {@code Deprecation}, RFC 8594 {@code Sunset}, and {@code Link} successor headers
 * to every response from the deprecated v2 Flight Operations routes ({@code /api/flights},
 * {@code /api/flights/**}, {@code /api/v2/flights}, {@code /api/v2/flights/**}) — including
 * {@code /import} and error responses ({@code 4xx}/{@code 5xx}) as well as security rejections.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class V2DeprecationHeaderFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String uri = request.getRequestURI();
        if (isDeprecatedV2Path(uri)) {
            response.setHeader(FlightController.DEPRECATION_HEADER, FlightController.DEPRECATION_DATE);
            response.setHeader(FlightController.SUNSET_HEADER, FlightController.SUNSET_DATE);
            response.setHeader("Link", FlightController.SUCCESSOR_LINK);
        }
        filterChain.doFilter(request, response);
    }

    static boolean isDeprecatedV2Path(String uri) {
        if (uri == null) {
            return false;
        }
        return uri.equals("/api/flights") || uri.equals("/api/flights/import")
                || uri.equals("/api/v2/flights") || uri.startsWith("/api/v2/flights/");
    }
}
