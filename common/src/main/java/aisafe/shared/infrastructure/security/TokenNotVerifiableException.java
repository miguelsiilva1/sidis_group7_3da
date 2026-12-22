package aisafe.shared.infrastructure.security;

/**
 * The public keys of Keycloak could not be fetched, so a token can be called neither valid nor invalid:
 * a replica that started while Keycloak was down.
 */
public class TokenNotVerifiableException extends RuntimeException {

    public TokenNotVerifiableException(Throwable cause) {
        super("The keys that verify the tokens are not available", cause);
    }
}
