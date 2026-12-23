package aisafe.flightops.infrastructure.saga;

import aisafe.shared.infrastructure.persistence.SharedDatabase;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The database of the SFO Saga instances: one PostgreSQL shared by every replica (Assignment 3,
 * WP1 a), so any of them can finish a Saga another one left halfway. Its structure is in
 * {@code db/saga-store}.
 */
@Component
public class SagaDatabase extends SharedDatabase {

    public SagaDatabase(@Value("${aisafe.saga-store.url}") String url,
                        @Value("${aisafe.saga-store.username}") String username,
                        @Value("${aisafe.saga-store.password}") String password) {
        super("saga-store", "classpath:db/saga-store", url, username, password, 3_000L);
    }
}
