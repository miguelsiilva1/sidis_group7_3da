package aisafe.airportsroutes.infrastructure;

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
 * Access rules of the Airports &amp; Routes service: the airport and route rules of the monolith,
 * the aircraft rules that moved here (US203, US227), plus the internal routes used by other
 * services and peers. Tokens are issued by Keycloak and
 * validated here without calling the issuer.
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
                        .requestMatchers("/internal/replicas/**").access(ServiceAccess.only("airports-routes"))
                        // Internal routes (copies of flights sent by flight-ops, queries from other services).
                        // Called with the service's own token (Client Credentials), never with a user's.
                        // The copies of flights (contracts C4 and C5): flight-ops only, as the same command over AMQP
                        .requestMatchers(HttpMethod.PUT, "/internal/flights/*").access(ServiceAccess.only("flight-ops"))
                        .requestMatchers("/internal/**").hasRole("SERVICE")
                        // WP #2A/2B - Airports
                        .requestMatchers(HttpMethod.POST, "/api/airports").hasRole("BACKOFFICE_OPERATOR") // US106, US207
                        .requestMatchers(HttpMethod.POST, "/api/airports/import").hasRole("BACKOFFICE_OPERATOR") // US225 (BONUS)
                        .requestMatchers(HttpMethod.POST, "/api/airports/*/photos").hasRole("BACKOFFICE_OPERATOR") // US207
                        .requestMatchers(HttpMethod.POST, "/api/airports/*/certifications").hasAnyRole("BACKOFFICE_OPERATOR", "ATCC") // US106a
                        .requestMatchers(HttpMethod.GET, "/api/airports/search").hasAnyRole("ATCC", "BACKOFFICE_OPERATOR", "AUDITOR") // US108
                        .requestMatchers(HttpMethod.GET, "/api/airports/statistics/**").hasAnyRole("BACKOFFICE_OPERATOR", "AUDITOR") // US210
                        .requestMatchers(HttpMethod.GET, "/api/airports/grouped").hasAnyRole("ATCC", "BACKOFFICE_OPERATOR", "AUDITOR") // US211
                        .requestMatchers(HttpMethod.GET, "/api/airports/*/photos/*").hasAnyRole("BACKOFFICE_OPERATOR", "ATCC", "AUDITOR") // US207
                        .requestMatchers(HttpMethod.GET, "/api/airports/*/routes").hasAnyRole("ATCC", "AUDITOR") // US209
                        .requestMatchers(HttpMethod.GET, "/api/airports/*").hasAnyRole("BACKOFFICE_OPERATOR", "ATCC", "AUDITOR") // US107
                        .requestMatchers(HttpMethod.PATCH, "/api/airports/*/status").hasRole("BACKOFFICE_OPERATOR") // US109
                        .requestMatchers(HttpMethod.PATCH, "/api/airports/*/details").hasRole("BACKOFFICE_OPERATOR") // US208
                        .requestMatchers(HttpMethod.DELETE, "/api/airports/*").hasRole("BACKOFFICE_OPERATOR") // EXTRAS (Delete Airport)
                        // WP #3A/3B - Routes
                        .requestMatchers(HttpMethod.GET, "/api/routes/export").hasAnyRole("BACKOFFICE_OPERATOR", "AUDITOR") // US228 (BONUS)
                        .requestMatchers(HttpMethod.POST, "/api/routes/import").hasRole("BACKOFFICE_OPERATOR") // US225 (BONUS)
                        .requestMatchers(HttpMethod.GET, "/api/network/total-distance").hasAnyRole("ATCC", "AUDITOR") // US215
                        .requestMatchers(HttpMethod.GET, "/api/routes/alternatives").hasAnyRole("ATCC", "AUDITOR") // US216
                        .requestMatchers(HttpMethod.GET, "/api/routes/compatible").hasAnyRole("ATCC", "AUDITOR") // US203 (moved from /api/aircrafts, D2)
                        .requestMatchers(HttpMethod.GET, "/api/routes/*/*/fuel-efficiency").hasAnyRole("ATCC", "AUDITOR") // US227 (BONUS, moved from /api/aircrafts, D2)
                        .requestMatchers(HttpMethod.POST, "/api/routes").hasRole("ATCC") // US110
                        .requestMatchers(HttpMethod.PUT, "/api/routes/*/*").hasAnyRole("ATCC", "BACKOFFICE_OPERATOR") // US112
                        .requestMatchers(HttpMethod.PATCH, "/api/routes/*/*/deactivate").hasAnyRole("ATCC", "BACKOFFICE_OPERATOR") // US112
                        .requestMatchers(HttpMethod.GET, "/api/routes/airport/*").hasAnyRole("ATCC", "AUDITOR") // US113
                        .requestMatchers(HttpMethod.GET, "/api/routes/search").hasAnyRole("ATCC", "AUDITOR") // US114
                        .requestMatchers(HttpMethod.GET, "/api/routes/*/*").hasAnyRole("ATCC", "AUDITOR") // US113
                        .requestMatchers(HttpMethod.GET, "/api/routes/*/*/history").hasAnyRole("ATCC", "AUDITOR") // US111
                        .requestMatchers(HttpMethod.GET, "/api/routes").hasAnyRole("ATCC", "AUDITOR") // US214
                        .requestMatchers(HttpMethod.DELETE, "/api/routes/*/*").hasRole("ATCC") // EXTRAS (Delete Route)
                        .anyRequest().authenticated()
                )
                .sessionManagement(sess -> sess.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)
                .headers(headers -> headers.frameOptions(HeadersConfigurer.FrameOptionsConfig::disable));

        return http.build();
    }
}
