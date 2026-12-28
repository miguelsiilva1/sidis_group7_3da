package aisafe.aircrafts.infrastructure.eventstore;

import aisafe.shared.infrastructure.persistence.SharedDatabase;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The database of the aircraft event store: one PostgreSQL shared by every replica (Assignment 3,
 * WP1 c). Its structure is in {@code db/event-store}.
 */
@Component
public class EventStoreDatabase extends SharedDatabase {

    public EventStoreDatabase(@Value("${aisafe.event-store.url}") String url,
                              @Value("${aisafe.event-store.username}") String username,
                              @Value("${aisafe.event-store.password}") String password) {
        super("event-store", "classpath:db/event-store", url, username, password);
    }
}
