package aisafe.shared.infrastructure.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * Filter that intercepts incoming HTTP requests to validate JWT tokens and set the authentication context.
 */
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtTokenValidator tokenValidator;

    public JwtAuthenticationFilter(JwtTokenValidator tokenValidator) {
        this.tokenValidator = tokenValidator;
    }

    /**
     * Intercepts the HTTP request to check for a valid JWT token in the Authorization header.
     * @param request the incoming HTTP request
     * @param response the HTTP response to be sent back to the client
     * @param filterChain the filter chain to pass the request
     * @throws ServletException if an error occurs during the filtering process
     * @throws IOException if an I/O error occurs during the filtering process
     */
    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String authHeader = request.getHeader("Authorization");

        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            String token = authHeader.substring(7);
            boolean valid;
            try {
                valid = tokenValidator.isTokenValid(token);
            } catch (TokenNotVerifiableException e) {
                // Not the fault of the client: 403 would say that its token is no good
                response.setHeader(HttpHeaders.RETRY_AFTER, "5");
                response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                return;
            }
            if (valid) {
                String subject = tokenValidator.extractSubject(token);
                List<String> roles = tokenValidator.extractRoles(token);
                var authorities = roles.stream()
                        .map(role -> new SimpleGrantedAuthority("ROLE_" + role))
                        .map(a -> (GrantedAuthority) a)
                        .toList();

                var authentication = new UsernamePasswordAuthenticationToken(
                        subject, null, authorities);
                SecurityContextHolder.getContext().setAuthentication(authentication);
                // For the audit trail (AuditFilter), which runs outside Spring Security
                request.setAttribute(AuditFilter.USER_ATTRIBUTE, subject);
                request.setAttribute(AuditFilter.ROLES_ATTRIBUTE, roles);
            }
        }

        filterChain.doFilter(request, response);
    }
}