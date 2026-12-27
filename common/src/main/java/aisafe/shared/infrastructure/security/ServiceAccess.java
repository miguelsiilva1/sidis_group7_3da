package aisafe.shared.infrastructure.security;

import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.core.Authentication;

import java.util.regex.Pattern;

/**
 * An access rule for an internal route that one service only may call, as {@code onlyFrom} is for a
 * command: the role SERVICE is not enough, the token must be that service's own (Client Credentials,
 * {@code service:<name>}; an HMAC token of one of its replicas is {@code service:<name>-<n>}, or
 * {@code service:<name>-read-<n>} of a query replica).
 */
public final class ServiceAccess {

    private ServiceAccess() {
    }

    public static <T> AuthorizationManager<T> only(String service) {
        Pattern name = Pattern.compile("service:" + Pattern.quote(service) + "(-read)?(-\\d+)?");
        return (authentication, context) -> {
            Authentication caller = authentication.get();
            boolean allowed = caller != null && caller.isAuthenticated()
                    && caller.getAuthorities().stream().anyMatch(a -> "ROLE_SERVICE".equals(a.getAuthority()))
                    && name.matcher(caller.getName()).matches();
            return new AuthorizationDecision(allowed);
        };
    }
}
