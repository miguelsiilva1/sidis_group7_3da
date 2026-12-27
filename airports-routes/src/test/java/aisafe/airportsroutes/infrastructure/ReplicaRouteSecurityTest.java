package aisafe.airportsroutes.infrastructure;

import aisafe.shared.infrastructure.peers.PeerClient;
import aisafe.shared.infrastructure.replication.ReplicaApplier;
import aisafe.shared.infrastructure.replication.ReplicaController;
import aisafe.shared.infrastructure.replication.ReplicaExporter;
import aisafe.shared.infrastructure.replication.ReplicaHandler;
import aisafe.shared.infrastructure.security.JwtAuthenticationFilter;
import aisafe.shared.infrastructure.security.JwtTokenValidator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** The replication routes are for the replicas of airports-routes alone: the role SERVICE is not enough. */
@WebMvcTest(ReplicaController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class})
@AutoConfigureMockMvc
class ReplicaRouteSecurityTest {

    // A type that does not exist: whoever passes the access rule gets 404
    private static final String ROUTE = "/internal/replicas/none";

    @Autowired private MockMvc mockMvc;
    @MockitoBean private ReplicaHandler<?> handler;
    @MockitoBean private ReplicaApplier applier;
    @MockitoBean private ReplicaExporter exporter;
    @MockitoBean private JwtTokenValidator tokenValidator;
    @MockitoBean private PeerClient peerClient;

    private void assertStatus(int expected) throws Exception {
        assertEquals(expected, mockMvc.perform(get(ROUTE)).andReturn().getResponse().getStatus());
        assertEquals(expected, mockMvc.perform(put(ROUTE).param("key", "k").contentType(MediaType.APPLICATION_JSON)
                .content("{\"key\":\"k\"}")).andReturn().getResponse().getStatus());
    }

    @Test
    @WithMockUser(username = "service:airports-routes", roles = "SERVICE")
    void ensureThisServiceMayReplicate() throws Exception {
        assertStatus(404);
    }

    @Test
    @WithMockUser(username = "service:airports-routes-1", roles = "SERVICE")
    void ensureAReplicaOfThisServiceMayReplicate() throws Exception {
        assertStatus(404);
    }

    @Test
    @WithMockUser(username = "service:airports-routes-read-0", roles = "SERVICE")
    void ensureAQueryReplicaOfThisServiceMayReplicate() throws Exception {
        assertStatus(404);
    }

    @Test
    @WithMockUser(username = "service:flight-ops", roles = "SERVICE")
    void ensureAnotherServiceMayNotReplicate() throws Exception {
        assertStatus(403);
    }
}
