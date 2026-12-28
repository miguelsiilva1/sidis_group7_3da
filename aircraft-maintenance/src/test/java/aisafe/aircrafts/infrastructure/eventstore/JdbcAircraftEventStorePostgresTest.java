package aisafe.aircrafts.infrastructure.eventstore;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Skipped where Docker is missing; the CI has it. */
@Testcontainers(disabledWithoutDocker = true)
class JdbcAircraftEventStorePostgresTest extends JdbcAircraftEventStoreContract {

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    private static EventStoreDatabase database;

    @BeforeAll
    static void open() {
        database = new EventStoreDatabase(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    @AfterAll
    static void close() {
        database.close();
    }

    @Override
    EventStoreDatabase database() {
        return database;
    }
}
