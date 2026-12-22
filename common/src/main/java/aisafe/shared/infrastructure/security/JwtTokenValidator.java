package aisafe.shared.infrastructure.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import javax.crypto.SecretKey;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Validates the JWTs that reach a service and reads the user and roles from them, without calling
 * whoever issued them.
 *
 * <p>Two issuers are accepted:</p>
 * <ul>
 *   <li><b>Keycloak</b> (Assignment 3), when {@code security.oauth2.issuer-uri} is set: RS256 signature
 *       checked against the realm's public keys ({@code security.oauth2.jwk-set-uri}, fetched once and
 *       cached), plus issuer, audience ({@code security.oauth2.audience}) and expiration. The user is
 *       {@code preferred_username}; the roles are the realm roles ({@code realm_access.roles}).</li>
 *   <li><b>The HMAC tokens of Assignments 1 and 2</b> (login service and {@link ServiceTokens}),
 *       signed with {@code security.jwt.secret}: only when that secret is given (it has no default) and
 *       {@code security.jwt.legacy-enabled} is true. With Keycloak, no secret is given.</li>
 * </ul>
 */
@Component
public class JwtTokenValidator {

    /** Roles Keycloak gives every user; they mean nothing to the services. */
    private static final Set<String> KEYCLOAK_DEFAULT_ROLES = Set.of("offline_access", "uma_authorization");
    private static final String SERVICE_ACCOUNT_PREFIX = "service-account-";

    private final SecretKey key;
    private final JwtDecoder keycloak;
    private final boolean legacyEnabled;

    /** HMAC tokens only, as in Assignments 1 and 2. */
    public JwtTokenValidator(String secret) {
        this(secret, (JwtDecoder) null, true);
    }

    @Autowired
    public JwtTokenValidator(@Value("${security.jwt.secret:}") String secret,
                             @Value("${security.oauth2.issuer-uri:}") String issuerUri,
                             @Value("${security.oauth2.jwk-set-uri:}") String jwkSetUri,
                             @Value("${security.oauth2.audience:aisafe}") String audience,
                             @Value("${security.jwt.legacy-enabled:true}") boolean legacyEnabled,
                             InternalHttp http) {
        this(secret, issuerUri.isBlank() ? null : keycloakDecoder(issuerUri, jwkSetUri, audience, http), legacyEnabled);
    }

    JwtTokenValidator(String secret, JwtDecoder keycloak, boolean legacyEnabled) {
        this.legacyEnabled = legacyEnabled && !secret.isBlank();
        this.key = this.legacyEnabled ? Keys.hmacShaKeyFor(Decoders.BASE64.decode(secret)) : null;
        this.keycloak = keycloak;
        if (keycloak == null && !this.legacyEnabled) {
            throw new IllegalStateException("No token issuer: set OAUTH2_ISSUER_URI (Keycloak) or JWT_SECRET (HMAC tokens)");
        }
    }

    /**
     * The decoder for Keycloak tokens. The keys come from the JWK set URI (inside the cluster), but the
     * issuer checked is the one Keycloak writes in the tokens (its public address): the two differ.
     */
    static JwtDecoder keycloakDecoder(String issuerUri, String jwkSetUri, String audience, InternalHttp http) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(
                jwkSetUri.isBlank() ? issuerUri + "/protocol/openid-connect/certs" : jwkSetUri)
                .restOperations(new RestTemplate(http.requestFactory(Duration.ofSeconds(1), Duration.ofSeconds(3))))
                .build();
        decoder.setJwtValidator(keycloakValidator(issuerUri, audience));
        return decoder;
    }

    /** Expiration and not-before (defaults), issuer and audience. */
    static OAuth2TokenValidator<Jwt> keycloakValidator(String issuerUri, String audience) {
        OAuth2TokenValidator<Jwt> audienceValidator = new JwtClaimValidator<Collection<String>>(
                JwtClaimNames.AUD, aud -> aud != null && aud.contains(audience));
        return new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuerUri), audienceValidator);
    }

    /**
     * Extracts the user from the given token: the Keycloak username, {@code service:<client>} for a
     * Keycloak service account, or the subject of an HMAC token.
     */
    public String extractSubject(String token) {
        return read(token).map(Principal::subject).orElseThrow(() -> new IllegalArgumentException("Invalid token"));
    }

    /** Extracts the roles from the given token. */
    public List<String> extractRoles(String token) {
        return read(token).map(Principal::roles).orElseThrow(() -> new IllegalArgumentException("Invalid token"));
    }

    /**
     * Checks whether the token comes from an accepted issuer, with a valid signature, and has not expired.
     *
     * @throws TokenNotVerifiableException when the keys of Keycloak could not be fetched
     */
    public boolean isTokenValid(String token) {
        return read(token).isPresent();
    }

    private Optional<Principal> read(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        if (keycloak != null) {
            try {
                return Optional.of(fromKeycloak(keycloak.decode(token)));
            } catch (BadJwtException e) {
                // Not a Keycloak token (or an invalid one): an HMAC token may still be accepted below
            } catch (org.springframework.security.oauth2.jwt.JwtException e) {
                throw new TokenNotVerifiableException(e);
            }
        }
        if (legacyEnabled) {
            try {
                Claims claims = Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
                @SuppressWarnings("unchecked")
                List<String> roles = (List<String>) claims.get("roles");
                return Optional.of(new Principal(claims.getSubject(), roles == null ? List.of() : roles));
            } catch (JwtException | IllegalArgumentException e) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    private static Principal fromKeycloak(Jwt jwt) {
        String username = jwt.getClaimAsString("preferred_username");
        String subject = username == null ? jwt.getSubject()
                : username.startsWith(SERVICE_ACCOUNT_PREFIX) ? "service:" + username.substring(SERVICE_ACCOUNT_PREFIX.length())
                : username;
        Map<String, Object> realmAccess = jwt.getClaimAsMap("realm_access");
        List<String> roles = realmAccess != null && realmAccess.get("roles") instanceof Collection<?> all
                ? all.stream().map(String::valueOf)
                     .filter(r -> !KEYCLOAK_DEFAULT_ROLES.contains(r) && !r.startsWith("default-roles-"))
                     .toList()
                : List.of();
        return new Principal(subject, roles);
    }

    private record Principal(String subject, List<String> roles) {
    }
}
