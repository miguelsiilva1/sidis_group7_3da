package aisafe.aircrafts.infrastructure.eventstore;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;

class JdbcAircraftEventStoreH2Test extends JdbcAircraftEventStoreContract {

    private static EventStoreDatabase database;

    @BeforeAll
    static void open() {
        database = new EventStoreDatabase("jdbc:h2:mem:aircraft-event-store-test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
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
