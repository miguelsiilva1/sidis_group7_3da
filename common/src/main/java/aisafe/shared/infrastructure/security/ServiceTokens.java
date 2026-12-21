package aisafe.shared.infrastructure.security;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import javax.crypto.SecretKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The token a service uses when it calls its peers or another service on its own behalf, with the
 * role {@code SERVICE}.
 *
 * <ul>
 *   <li><b>Client Credentials</b> (Assignment 3), when {@code security.oauth2.client-id} is set: the
 *   service proves who it is to Keycloak with its client id and secret, and gets an access token.</li>
 *   <li><b>HMAC token signed here</b> (Assignments 1 and 2) otherwise: subject
 *   {@code service:<node id>}, signed with {@code security.jwt.secret}.</li>
 * </ul>
 *
 * <p>The token is kept and asked for again when a fifth of its lifetime is left. If Keycloak does not
 * answer then, the current token is used while it is valid, so a short stop of Keycloak is not noticed.</p>
 */
@Component
public class ServiceTokens {

    private static final Logger log = LoggerFactory.getLogger(ServiceTokens.class);
    private static final Duration HMAC_LIFETIME = Duration.ofMinutes(10);
    /** After a failed attempt, how long the current token is used before asking again. */
    private static final Duration RETRY_AFTER = Duration.ofSeconds(5);
    /** A token this close to its end could expire on the way to the other service. */
    private static final Duration SAFETY_MARGIN = Duration.ofSeconds(5);

    private final Supplier<Issued> issuer;
    /** Replaced only by the tests. */
    Clock clock = Clock.systemUTC();
    private String token;
    private Instant renewAt = Instant.EPOCH;
    private Instant expiresAt = Instant.EPOCH;
    /** Without a token to use, callers fail at once until then, in place of waiting for Keycloak in a queue. */
    private Instant failUntil = Instant.EPOCH;

    /** HMAC tokens, as in Assignments 1 and 2. */
    public ServiceTokens(String secret, String nodeId) {
        this.issuer = hmac(secret, nodeId);
    }

    @Autowired
    public ServiceTokens(@Value("${security.jwt.secret:}") String secret,
                         @Value("${aisafe.node.id}") String nodeId,
                         @Value("${security.oauth2.issuer-uri:}") String issuerUri,
                         @Value("${security.oauth2.token-uri:}") String tokenUri,
                         @Value("${security.oauth2.client-id:}") String clientId,
                         @Value("${security.oauth2.client-secret:}") String clientSecret,
                         InternalHttp http) {
        if (!clientId.isBlank()) {
            this.issuer = clientCredentials(
                    tokenUri.isBlank() ? issuerUri + "/protocol/openid-connect/token" : tokenUri,
                    clientId, clientSecret, http);
        } else if (!secret.isBlank()) {
            this.issuer = hmac(secret, nodeId);
        } else {
            throw new IllegalStateException("This service has no identity of its own: set "
                    + "OAUTH2_CLIENT_ID and OAUTH2_CLIENT_SECRET (Keycloak), or JWT_SECRET (HMAC tokens)");
        }
    }

    /**
     * A valid token for this service.
     *
     * @throws ServiceTokenException if there is none and Keycloak does not issue one
     */
    public synchronized String current() {
        Instant now = clock.instant();
        if (now.isBefore(renewAt)) {
            return token;
        }
        if (now.isBefore(failUntil)) {
            throw new ServiceTokenException("The authorisation server did not issue a service token a moment ago", null);
        }
        try {
            Issued issued = issuer.get();
            token = issued.token();
            expiresAt = now.plus(issued.lifetime());
            renewAt = now.plus(issued.lifetime().multipliedBy(4).dividedBy(5));
        } catch (RestClientException e) {
            if (token == null || now.isAfter(expiresAt.minus(SAFETY_MARGIN))) {
                failUntil = clock.instant().plus(RETRY_AFTER);
                throw new ServiceTokenException("The authorisation server did not issue a service token", e);
            }
            log.warn("Service token not renewed, the current one is valid until {}: {}", expiresAt, e.getMessage());
            Instant retryAt = now.plus(RETRY_AFTER);
            Instant lastUse = expiresAt.minus(SAFETY_MARGIN);
            renewAt = retryAt.isBefore(lastUse) ? retryAt : lastUse;
        }
        return token;
    }

    private static Supplier<Issued> clientCredentials(String tokenUri, String clientId, String clientSecret, InternalHttp http) {
        RestClient client = RestClient.builder()
                .requestFactory(http.requestFactory(Duration.ofSeconds(1), Duration.ofSeconds(3)))
                .build();
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        return () -> {
            Map<?, ?> answer = client.post().uri(tokenUri)
                    .headers(h -> h.setBasicAuth(clientId, clientSecret))
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(Map.class);
            if (answer == null || !(answer.get("access_token") instanceof String accessToken)
                    || !(answer.get("expires_in") instanceof Number seconds)) {
                throw new RestClientException("No access token in the answer of " + tokenUri);
            }
            return new Issued(accessToken, Duration.ofSeconds(seconds.longValue()));
        };
    }

    private static Supplier<Issued> hmac(String secret, String nodeId) {
        SecretKey key = Keys.hmacShaKeyFor(Decoders.BASE64.decode(secret));
        return () -> {
            Instant now = Instant.now();
            return new Issued(Jwts.builder()
                    .subject("service:" + nodeId)
                    .claim("roles", List.of("SERVICE"))
                    .issuedAt(Date.from(now))
                    .expiration(Date.from(now.plus(HMAC_LIFETIME)))
                    .signWith(key)
                    .compact(), HMAC_LIFETIME);
        };
    }

    private record Issued(String token, Duration lifetime) {
    }
}
