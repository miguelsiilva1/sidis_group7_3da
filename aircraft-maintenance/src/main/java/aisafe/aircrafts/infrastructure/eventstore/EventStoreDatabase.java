package aisafe.aircrafts.infrastructure.eventstore;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The database of the aircraft event store: one PostgreSQL shared by every replica (Assignment 3,
 * WP1 c), apart from the replica's own H2 that keeps everything else.
 *
 * <p>It is not a Spring {@code DataSource} or transaction manager bean on purpose: those of the
 * replica's H2 (JPA, Flyway of {@code db/migration}) stay as they are. Its structure comes from
 * {@code db/event-store}, applied here when the service starts.</p>
 */
@Component
public class EventStoreDatabase implements AutoCloseable {

    /** Three replicas share one small PostgreSQL: a few connections each are enough. */
    private static final int POOL_SIZE = 5;

    private final HikariDataSource dataSource;
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;

    public EventStoreDatabase(@Value("${aisafe.event-store.url}") String url,
                              @Value("${aisafe.event-store.username}") String username,
                              @Value("${aisafe.event-store.password}") String password) {
        HikariConfig config = new HikariConfig();
        config.setPoolName("event-store");
        config.setJdbcUrl(url);
        config.setUsername(username);
        config.setPassword(password);
        config.setMaximumPoolSize(POOL_SIZE);
        this.dataSource = new HikariDataSource(config);
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/event-store")
                .load()
                .migrate();
        this.jdbc = JdbcClient.create(dataSource);
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    public JdbcClient jdbc() {
        return jdbc;
    }

    /** Transactions of the event store, apart from those of the replica's H2 ({@code @Transactional}). */
    public TransactionTemplate transactions() {
        return transactions;
    }

    @Override
    public void close() {
        dataSource.close();
    }
}
