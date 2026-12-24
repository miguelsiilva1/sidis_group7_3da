package aisafe.aircraftmaintenance.infrastructure;

import aisafe.aircrafts.infrastructure.eventstore.EventStoreDatabase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Readiness reflects the databases of the replica (WP2): without the event store its replicas share,
 * the replica stops taking requests, but liveness stays up, so it is not restarted for it.
 */
@SpringBootTest(properties = {"aisafe.event-store.url=jdbc:h2:mem:readiness-events;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "aisafe.event-store.projection-delay-ms=3600000", "aisafe.event-store.publication-delay-ms=3600000"})
@AutoConfigureMockMvc
@ActiveProfiles("jpa")
@DirtiesContext
class ReadinessTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private EventStoreDatabase eventStore;

    @Test
    void ensureReadinessFollowsTheSharedStoreAndLivenessDoesNot() throws Exception {
        mockMvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());

        eventStore.close();

        mockMvc.perform(get("/actuator/health/readiness")).andExpect(status().isServiceUnavailable());
        mockMvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
    }
}
