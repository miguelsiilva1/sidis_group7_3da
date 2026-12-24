package aisafe.flightops.infrastructure;

import aisafe.shared.infrastructure.security.JwtAuthenticationFilter;
import aisafe.shared.infrastructure.security.ServiceAccess;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.access.hierarchicalroles.RoleHierarchyImpl;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Access rules of the Flight Operations service: the flight rules of the monolith,
 * plus the internal routes used by other services and peers. Tokens are issued by Keycloak
 * and validated here without calling the issuer.
 *
 * <p>Roles of Assignment 3: FLIGHT_PLANNER inherits what ATCC can do here, MAINTENANCE_ENGINEER has
 * nothing to do in this service, and AUDITOR reads everything ({@code GET}) and changes nothing.</p>
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthFilter;

    public SecurityConfig(JwtAuthenticationFilter jwtAuthFilter) {
        this.jwtAuthFilter = jwtAuthFilter;
    }

    @Bean
    public RoleHierarchy roleHierarchy() {
        return RoleHierarchyImpl.fromHierarchy("""
                ROLE_ADMIN > ROLE_BACKOFFICE_OPERATOR
                ROLE_ADMIN > ROLE_ATCC
                ROLE_ADMIN > ROLE_MAINTENANCE_TECHNICIAN
                ROLE_ADMIN > ROLE_MAINTENANCE_SUPERVISOR
                ROLE_ADMIN > ROLE_FLIGHT_PLANNER
                ROLE_ADMIN > ROLE_MAINTENANCE_ENGINEER
                ROLE_ADMIN > ROLE_AUDITOR
                ROLE_FLIGHT_PLANNER > ROLE_ATCC
                """);
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/error").permitAll()
                        .requestMatchers("/actuator/health/**", "/actuator/prometheus", "/readyz").permitAll()
                        .requestMatchers("/h2-console/**").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        // Replication between replicas of this service: only the replicas themselves, not another service.
                        .requestMatchers("/internal/replicas/**").access(ServiceAccess.only("flight-ops"))
                        // Internal routes used by other services and peers, with their own token (Client Credentials).
                        .requestMatchers("/internal/**").hasRole("SERVICE")
                        // WP #3A/3B - Flights (v2 at /api/flights and /api/v2/flights, v3 at /api/v3/flights)
                        .requestMatchers(HttpMethod.POST, "/api/flights/import", "/api/v2/flights/import").hasRole("BACKOFFICE_OPERATOR") // US225 (BONUS)
                        .requestMatchers(HttpMethod.POST, "/api/flights", "/api/v2/flights", "/api/v3/flights").hasRole("ATCC") // US212
                        .requestMatchers(HttpMethod.GET, "/api/flights", "/api/v2/flights", "/api/v3/flights").hasAnyRole("ATCC", "AUDITOR") // US213
                        .requestMatchers(HttpMethod.GET, "/api/flights/reports/utilization").hasAnyRole("BACKOFFICE_OPERATOR", "AUDITOR") // US229 (BONUS)
                        .anyRequest().authenticated()
                )
                .sessionManagement(sess -> sess.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)
                .headers(headers -> headers.frameOptions(HeadersConfigurer.FrameOptionsConfig::disable));

        return http.build();
    }
}
