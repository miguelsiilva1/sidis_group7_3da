package aisafe.flightops.infrastructure.saga;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;

class SagaStoreH2Test extends SagaStoreContract {

    private static SagaDatabase database;

    @BeforeAll
    static void open() {
        database = new SagaDatabase("jdbc:h2:mem:saga-store-h2-test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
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
