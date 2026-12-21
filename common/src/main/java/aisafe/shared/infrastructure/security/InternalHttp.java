package aisafe.shared.infrastructure.security;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;

import javax.net.ssl.SSLContext;
import java.net.http.HttpClient;
import java.time.Duration;

/**
 * How a service connects to the others (its peers, other services, Keycloak).
 *
 * <p>With {@code aisafe.tls.bundle} set (profile {@code tls}), every connection uses mutual TLS: this
 * service shows its own certificate and only accepts servers whose certificate was signed by the
 * group's private CA and names the host that was called. Without it, plain HTTP (local development).</p>
 */
@Component
public class InternalHttp {

    private final SSLContext sslContext;

    @Autowired
    public InternalHttp(SslBundles bundles, @Value("${aisafe.tls.bundle:}") String bundle) {
        this(bundle.isBlank() ? null : bundles.getBundle(bundle).createSslContext());
    }

    private InternalHttp(SSLContext sslContext) {
        this.sslContext = sslContext;
    }

    /** No certificate: for tests and local development. */
    public static InternalHttp plain() {
        return new InternalHttp(null);
    }

    public HttpClient client(Duration connectTimeout) {
        HttpClient.Builder builder = HttpClient.newBuilder().connectTimeout(connectTimeout);
        if (sslContext != null) {
            builder.sslContext(sslContext);
        }
        return builder.build();
    }

    public JdkClientHttpRequestFactory requestFactory(Duration connectTimeout, Duration readTimeout) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client(connectTimeout));
        factory.setReadTimeout(readTimeout);
        return factory;
    }
}
