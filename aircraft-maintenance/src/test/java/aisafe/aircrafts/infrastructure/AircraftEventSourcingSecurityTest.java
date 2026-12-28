package aisafe.aircrafts.infrastructure;

import aisafe.aircraftmaintenance.infrastructure.SecurityConfig;
import aisafe.aircrafts.application.ViewAircraftHistoryUseCase;
import aisafe.aircrafts.application.ViewAircraftStateUseCase;
import aisafe.aircrafts.infrastructure.eventstore.AircraftTableProjection;
import aisafe.shared.infrastructure.peers.PeerClient;
import aisafe.shared.infrastructure.security.JwtAuthenticationFilter;
import aisafe.shared.infrastructure.security.JwtTokenValidator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Who may read the aircraft's past and history (the audit trail), and rebuild its projection. */
@WebMvcTest(AircraftEventSourcingController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class})
@AutoConfigureMockMvc
class AircraftEventSourcingSecurityTest {

    @Autowired private MockMvc mockMvc;
    @MockitoBean private ViewAircraftStateUseCase viewState;
    @MockitoBean private ViewAircraftHistoryUseCase viewHistory;
    @MockitoBean private AircraftTableProjection projection;
    @MockitoBean private JwtTokenValidator tokenValidator;
    @MockitoBean private PeerClient peerClient;

    @Test
    @WithMockUser(roles = "AUDITOR")
    void ensureTheAuditorReadsTheHistoryAndThePast() throws Exception {
        when(viewHistory.execute(org.mockito.ArgumentMatchers.any())).thenReturn(List.of());
        mockMvc.perform(get("/api/v3/aircraft/CS-TKA/events")).andExpect(status().isOk());
        mockMvc.perform(get("/api/v3/aircraft/CS-TKA/state")).andExpect(status().isOk());
    }

    @Test
    @WithMockUser(roles = "ATCC")
    void ensureOtherRolesReadThePastButNotTheHistory() throws Exception {
        mockMvc.perform(get("/api/v3/aircraft/CS-TKA/state")).andExpect(status().isOk());
        mockMvc.perform(get("/api/v3/aircraft/CS-TKA/events")).andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "AUDITOR")
    void ensureOnlyTheAdministratorRebuildsTheProjection() throws Exception {
        mockMvc.perform(post("/api/v3/aircraft/projections/rebuild")).andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void ensureTheAdministratorRebuildsTheProjection() throws Exception {
        mockMvc.perform(post("/api/v3/aircraft/projections/rebuild")).andExpect(status().isOk());
    }
}
