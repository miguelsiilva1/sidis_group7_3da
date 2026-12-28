package aisafe.shared.infrastructure.security;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Tokens issued by Keycloak: signature, issuer, audience, expiration, and how user and roles are read. */
class JwtTokenValidatorKeycloakTest {

    private static final String SECRET = "dW5pdC10ZXN0cy1vbmx5LW5vdC1hLXJlYWwtc2VjcmV0LTAxMjM0NTY3ODk=";
    private static final String ISSUER = "https://auth.aisafe.local/realms/aisafe";
    private static final String AUDIENCE = "aisafe";

    private static final KeyPair KEYS = rsa();
    private static final KeyPair OTHER_KEYS = rsa();

    private static KeyPair rsa() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static JwtTokenValidator validator(boolean legacyEnabled) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) KEYS.getPublic()).build();
        decoder.setJwtValidator(JwtTokenValidator.keycloakValidator(ISSUER, AUDIENCE));
        return new JwtTokenValidator(SECRET, decoder, legacyEnabled);
    }

    private static String keycloakToken(KeyPair keys, String issuer, String audience, long expiresInMs,
                                        String username, List<String> roles) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .audience(audience)
                .subject("6f1c0d8e-2b7a-4c55-9a51-0d3c2f7e9b10")
                .claim("preferred_username", username)
                .claim("realm_access", Map.of("roles", roles))
                .issueTime(new Date())
                .expirationTime(new Date(System.currentTimeMillis() + expiresInMs))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
        jwt.sign(new RSASSASigner(keys.getPrivate()));
        return jwt.serialize();
    }

    private static String hmacToken() {
        return Jwts.builder()
                .subject("service:airports-routes-0")
                .claim("roles", List.of("SERVICE"))
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(Keys.hmacShaKeyFor(Decoders.BASE64.decode(SECRET)))
                .compact();
    }

    @Test
    void ensureValidKeycloakTokenGivesUsernameAndRealmRolesWithoutKeycloakDefaults() throws Exception {
        String token = keycloakToken(KEYS, ISSUER, AUDIENCE, 60_000, "planner",
                List.of("FLIGHT_PLANNER", "offline_access", "uma_authorization", "default-roles-aisafe"));
        JwtTokenValidator validator = validator(true);

        assertTrue(validator.isTokenValid(token));
        assertEquals("planner", validator.extractSubject(token));
        assertEquals(List.of("FLIGHT_PLANNER"), validator.extractRoles(token));
    }

    @Test
    void ensureServiceAccountIsReadAsService() throws Exception {
        String token = keycloakToken(KEYS, ISSUER, AUDIENCE, 60_000, "service-account-flight-ops", List.of("SERVICE"));

        assertEquals("service:flight-ops", validator(true).extractSubject(token));
    }

    @Test
    void ensureTokenForAnotherAudienceIsRefused() throws Exception {
        assertFalse(validator(true).isTokenValid(keycloakToken(KEYS, ISSUER, "account", 60_000, "planner", List.of("ADMIN"))));
    }

    @Test
    void ensureTokenFromAnotherIssuerIsRefused() throws Exception {
        assertFalse(validator(true).isTokenValid(
                keycloakToken(KEYS, "https://evil.example/realms/aisafe", AUDIENCE, 60_000, "planner", List.of("ADMIN"))));
    }

    @Test
    void ensureExpiredKeycloakTokenIsRefused() throws Exception {
        // Beyond the 60 s of clock skew the default validator allows
        assertFalse(validator(true).isTokenValid(keycloakToken(KEYS, ISSUER, AUDIENCE, -120_000, "planner", List.of("ADMIN"))));
    }

    @Test
    void ensureTokenSignedWithAnotherKeyIsRefused() throws Exception {
        assertFalse(validator(true).isTokenValid(keycloakToken(OTHER_KEYS, ISSUER, AUDIENCE, 60_000, "planner", List.of("ADMIN"))));
    }

    @Test
    void ensureKeycloakDownIsNotTakenAsAnInvalidToken() throws Exception {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri("http://localhost:1/certs").build();
        JwtTokenValidator noKeys = new JwtTokenValidator(SECRET, decoder, true);
        String token = keycloakToken(KEYS, ISSUER, AUDIENCE, 60_000, "planner", List.of("FLIGHT_PLANNER"));

        assertThrows(TokenNotVerifiableException.class, () -> noKeys.isTokenValid(token));
        assertFalse(noKeys.isTokenValid("not-a-token"));
        assertTrue(noKeys.isTokenValid(hmacToken()));
    }

    @Test
    void ensureHmacTokensAreAcceptedOnlyWhileLegacyIsEnabled() {
        assertTrue(validator(true).isTokenValid(hmacToken()));
        assertFalse(validator(false).isTokenValid(hmacToken()));
    }
}
