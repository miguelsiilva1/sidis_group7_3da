package aisafe.aircraftmaintenance.infrastructure;

import aisafe.aircrafts.application.ViewAircraftHistoryUseCase;
import aisafe.aircrafts.application.ViewAircraftStateUseCase;
import aisafe.aircrafts.infrastructure.AircraftEventSourcingController;
import aisafe.aircrafts.infrastructure.eventstore.AircraftTableProjection;
import aisafe.shared.infrastructure.peers.PeerClient;
import aisafe.shared.infrastructure.security.JwtAuthenticationFilter;
import aisafe.shared.infrastructure.security.JwtTokenValidator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * The roles of Assignment 3 in this service, checked on the access rules alone: a request the rules
 * let through reaches no handler here (404), one they refuse gets 403.
 */
@WebMvcTest(AircraftEventSourcingController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class})
@AutoConfigureMockMvc
class AircraftMaintenanceRolesSecurityTest {

    /** Every GET rule of this service. */
    private static final List<String> READS = List.of(
            "/api/aircrafts", "/api/aircrafts/search", "/api/aircrafts/CS-TKA", "/api/aircrafts/CS-TKA/operational-hours",
            "/api/aircrafts/CS-TKA/utilization", "/api/aircraftModels", "/api/aircraftModels/top-utilized",
            "/api/aircraftModels/A320", "/api/aircraftModels/A320/image", "/api/maintenance/parts/search",
            "/api/maintenance/records/hours", "/api/maintenance/records/due", "/api/maintenance/records/search",
            "/api/maintenance/records/ongoing", "/api/maintenance/records/aircraft/CS-TKA",
            "/api/maintenance/records/cost/aircraft/CS-TKA", "/api/maintenance/records/cost/model/A320",
            "/api/maintenance/records/turnaround/model/A320", "/api/v3/aircraft/CS-TKA/events");

    @Autowired private MockMvc mockMvc;
    @MockitoBean private ViewAircraftStateUseCase viewState;
    @MockitoBean private ViewAircraftHistoryUseCase viewHistory;
    @MockitoBean private AircraftTableProjection projection;
    @MockitoBean private JwtTokenValidator tokenValidator;
    @MockitoBean private PeerClient peerClient;

    private int status(HttpMethod method, String path) throws Exception {
        return mockMvc.perform(request(method, path)).andReturn().getResponse().getStatus();
    }

    private void allowed(HttpMethod method, String path) throws Exception {
        assertNotEquals(403, status(method, path), method + " " + path);
    }

    private void refused(HttpMethod method, String path) throws Exception {
        assertEquals(403, status(method, path), method + " " + path);
    }

    @Test
    @WithMockUser(roles = "AUDITOR")
    void ensureTheAuditorReadsEverythingAndChangesNothing() throws Exception {
        for (String path : READS) {
            allowed(HttpMethod.GET, path);
        }
        refused(HttpMethod.POST, "/api/aircrafts");
        refused(HttpMethod.PATCH, "/api/aircrafts/CS-TKA");
        refused(HttpMethod.DELETE, "/api/aircrafts/CS-TKA");
        refused(HttpMethod.POST, "/api/aircraftModels");
        refused(HttpMethod.POST, "/api/maintenance/records");
        refused(HttpMethod.PATCH, "/api/maintenance/records/1");
        refused(HttpMethod.POST, "/api/v3/aircraft/projections/rebuild");
    }

    @Test
    @WithMockUser(roles = "FLIGHT_PLANNER")
    void ensureTheFlightPlannerHasWhatTheAtccHas() throws Exception {
        allowed(HttpMethod.GET, "/api/aircrafts");
        allowed(HttpMethod.GET, "/api/aircrafts/CS-TKA/utilization");
        allowed(HttpMethod.GET, "/api/maintenance/records/due");
        allowed(HttpMethod.POST, "/api/aircrafts");
        refused(HttpMethod.PATCH, "/api/aircrafts/CS-TKA");
        refused(HttpMethod.POST, "/api/maintenance/records");
        refused(HttpMethod.GET, "/api/v3/aircraft/CS-TKA/events");
    }

    @Test
    @WithMockUser(roles = "MAINTENANCE_ENGINEER")
    void ensureTheMaintenanceEngineerHasWhatTheTechnicianAndTheSupervisorHave() throws Exception {
        allowed(HttpMethod.POST, "/api/maintenance/records");
        allowed(HttpMethod.PATCH, "/api/maintenance/records/1");
        allowed(HttpMethod.POST, "/api/maintenance/templates");
        allowed(HttpMethod.POST, "/api/maintenance/parts");
        allowed(HttpMethod.GET, "/api/maintenance/records/due");
        allowed(HttpMethod.GET, "/api/maintenance/records/cost/aircraft/CS-TKA");
        refused(HttpMethod.POST, "/api/aircrafts");
        refused(HttpMethod.PATCH, "/api/aircraftModels/A320");
        refused(HttpMethod.GET, "/api/v3/aircraft/CS-TKA/events");
    }
}
