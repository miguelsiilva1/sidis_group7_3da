package aisafe.shared.infrastructure.persistence;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Health {@code sharedStore}: the PostgreSQL shared by the replicas of this service (event store,
 * slots or Sagas) answers. Part of readiness (WP2), with the replica's H2 ({@code db}) and RabbitMQ
 * ({@code rabbit}): a replica that cannot reach them takes no requests, but is not restarted
 * (liveness), since restarting does not bring a database back.
 */
@Component
public class SharedStoreHealthIndicator extends AbstractHealthIndicator {

    private final List<SharedDatabase> databases;

    public SharedStoreHealthIndicator(ObjectProvider<SharedDatabase> databases) {
        super("The shared store does not answer");
        this.databases = databases.orderedStream().toList();
    }

    @Override
    protected void doHealthCheck(Health.Builder builder) {
        for (SharedDatabase database : databases) {
            // Fails within the 1 s the pool waits for a connection
            database.jdbc().sql("SELECT 1").query(Integer.class).single();
            builder.withDetail(database.name(), "UP");
        }
        builder.up();
    }
}
