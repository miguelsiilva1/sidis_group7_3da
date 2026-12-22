package aisafe.slots.infrastructure.slotstore;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;

class SlotStoreH2Test extends SlotStoreContract {

    private static SlotDatabase database;

    @BeforeAll
    static void open() {
        database = new SlotDatabase("jdbc:h2:mem:slot-store-h2-test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
    }

    @AfterAll
    static void close() {
        database.close();
    }

    @Override
    SlotDatabase database() {
        return database;
    }
}
