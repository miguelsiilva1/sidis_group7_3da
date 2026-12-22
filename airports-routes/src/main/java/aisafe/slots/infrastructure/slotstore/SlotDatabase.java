package aisafe.slots.infrastructure.slotstore;

import aisafe.shared.infrastructure.persistence.SharedDatabase;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The database of the departure slots: one PostgreSQL shared by every replica, so the unique
 * constraint that keeps an hour within its capacity holds for all of them (ADR 0002). Its
 * structure is in {@code db/slot-store}.
 */
@Component
public class SlotDatabase extends SharedDatabase {

    public SlotDatabase(@Value("${aisafe.slot-store.url}") String url,
                        @Value("${aisafe.slot-store.username}") String username,
                        @Value("${aisafe.slot-store.password}") String password) {
        super("slot-store", "classpath:db/slot-store", url, username, password);
    }
}
