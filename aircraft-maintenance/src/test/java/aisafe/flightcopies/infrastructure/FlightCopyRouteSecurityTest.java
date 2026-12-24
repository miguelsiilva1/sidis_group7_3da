package aisafe.flightcopies.infrastructure;

import aisafe.aircraftmaintenance.infrastructure.SecurityConfig;
import aisafe.flightcopies.application.RecordFlightCopyUseCase;
import aisafe.shared.infrastructure.peers.PeerClient;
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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** The copy of a flight over HTTP (contract C4) is flight-ops's alone, as the same command over AMQP. */
@WebMvcTest(FlightCopyController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class})
@AutoConfigureMockMvc
class FlightCopyRouteSecurityTest {

    private static final String BODY = """
            {"id":"f-1","departureDateTime":"2026-11-01T10:00:00Z","arrivalDateTime":"2026-11-01T12:00:00Z",
             "status":"SCHEDULED","originIataCode":"LIS","destinationIataCode":"OPO",
             "aircraftRegistration":"CS-TKA","version":1}
            """;

    @Autowired private MockMvc mockMvc;
    @MockitoBean private RecordFlightCopyUseCase recordFlightCopy;
    @MockitoBean private JwtTokenValidator tokenValidator;
    @MockitoBean private PeerClient peerClient;

    private int status() throws Exception {
        return mockMvc.perform(put("/internal/flights/f-1").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andReturn().getResponse().getStatus();
    }

    @Test
    @WithMockUser(username = "service:flight-ops", roles = "SERVICE")
    void ensureFlightOpsMaySendTheCopy() throws Exception {
        assertNotEquals(403, status());
    }

    @Test
    @WithMockUser(username = "service:flight-ops-2", roles = "SERVICE")
    void ensureAReplicaOfFlightOpsMaySendTheCopy() throws Exception {
        assertNotEquals(403, status());
    }

    @Test
    @WithMockUser(username = "service:aircraft-maintenance", roles = "SERVICE")
    void ensureAnotherServiceMayNotSendTheCopy() throws Exception {
        assertEquals(403, status());
        verifyNoInteractions(recordFlightCopy);
    }

    @Test
    @WithMockUser(username = "service:flight-ops-evil", roles = "SERVICE")
    void ensureANameThatOnlyStartsLikeFlightOpsMayNotSendTheCopy() throws Exception {
        assertEquals(403, status());
    }

    @Test
    @WithMockUser(username = "service:flight-ops", roles = "ATCC")
    void ensureTheNameWithoutTheServiceRoleIsNotEnough() throws Exception {
        assertEquals(403, status());
    }
}
