package aisafe.flights.infrastructure;

import aisafe.flightops.infrastructure.SecurityConfig;
import aisafe.flights.application.GenerateFlightUtilizationReportUseCase;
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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(FlightUtilizationController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class})
@AutoConfigureMockMvc
class InternalRoutesSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private GenerateFlightUtilizationReportUseCase useCase;
    @MockitoBean
    private JwtTokenValidator jwtTokenValidator;
    @MockitoBean
    private PeerClient peerClient;

    /** The internal routes are for the services themselves: no user, not even an administrator, gets in. */
    @Test
    @WithMockUser(roles = "ADMIN")
    void ensureInternalRoutesRefuseUsers() throws Exception {
        mockMvc.perform(get("/internal/anything")).andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "SERVICE")
    void ensureInternalRoutesAcceptServices() throws Exception {
        mockMvc.perform(get("/internal/anything")).andExpect(status().isNotFound());
    }
}
