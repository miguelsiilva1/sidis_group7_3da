package aisafe.shared.infrastructure.security;

import org.springframework.web.client.RestClientException;

/** This service has no valid token of its own and the authorisation server did not give it one. */
public class ServiceTokenException extends RestClientException {

    public ServiceTokenException(String message, Throwable cause) {
        super(message, cause);
    }
}
