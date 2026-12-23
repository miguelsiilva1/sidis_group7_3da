package aisafe.shared.infrastructure.persistence;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A small PostgreSQL shared by every replica of one service (Assignment 3), apart from the
 * replica's own H2 that keeps everything else.
 *
 * <p>It is not a Spring {@code DataSource} or transaction manager bean on purpose: those of the
 * replica's H2 (JPA, Flyway of {@code db/migration}) stay as they are. Its structure comes from
 * its own migrations, applied here when the service starts; Flyway locks the database while it
 * migrates, so replicas starting together wait for each other.</p>
 */
public abstract class SharedDatabase implements AutoCloseable {

    /** Three replicas share one small PostgreSQL: a few connections each are enough. */
    private static final int POOL_SIZE = 5;

    private final HikariDataSource dataSource;
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;

    protected SharedDatabase(String name, String migrations, String url, String username, String password) {
        this(name, migrations, url, username, password, 30_000L);
    }

    protected SharedDatabase(String name, String migrations, String url, String username, String password,
                             long connectionTimeoutMs) {
        HikariConfig config = new HikariConfig();
        config.setPoolName(name);
        config.setJdbcUrl(url);
        config.setUsername(username);
        config.setPassword(password);
        config.setMaximumPoolSize(POOL_SIZE);
        config.setConnectionTimeout(connectionTimeoutMs);
        this.dataSource = new HikariDataSource(config);
        Flyway.configure()
                .dataSource(dataSource)
                .locations(migrations)
                .load()
                .migrate();
        this.jdbc = JdbcClient.create(dataSource);
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    public JdbcClient jdbc() {
        return jdbc;
    }

    /** Transactions of this database, apart from those of the replica's H2 ({@code @Transactional}). */
    public TransactionTemplate transactions() {
        return transactions;
    }

    @Override
    public void close() {
        dataSource.close();
    }
}
