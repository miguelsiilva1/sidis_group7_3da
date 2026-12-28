package aisafe.flightops.infrastructure.saga;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Skipped where Docker is missing; the CI has it. */
@Testcontainers(disabledWithoutDocker = true)
class SagaStorePostgresTest extends SagaStoreContract {

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    private static SagaDatabase database;

    @BeforeAll
    static void open() {
        database = new SagaDatabase(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    @AfterAll
    static void close() {
        database.close();
    }

    @Override
    SagaDatabase database() {
        return database;
    }
}
