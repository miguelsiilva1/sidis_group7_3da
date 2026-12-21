package aisafe.routes.infrastructure;

import aisafe.routes.application.*;
import aisafe.routes.domain.RouteRepository;
import aisafe.shared.application.ExportedFile;
import aisafe.shared.infrastructure.security.JwtTokenValidator;
import aisafe.shared.infrastructure.peers.PeerClient;
import aisafe.shared.infrastructure.security.JwtAuthenticationFilter;
import aisafe.airportsroutes.infrastructure.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(RouteController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class})
@AutoConfigureMockMvc
class RouteControllerExportIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ExportRouteNetworkUseCase exportRouteNetwork;

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private ImportRoutesUseCase importRoutesUseCase;


    @MockitoBean
    private CreateRouteUseCase createRoute;
    @MockitoBean
    private ViewRouteHistoryUseCase viewRouteHistory;
    @MockitoBean
    private UpdateRouteUseCase updateRoute;
    @MockitoBean
    private DeactivateRouteUseCase deactivateRoute;
    @MockitoBean
    private ViewRouteDetailsUseCase viewRouteDetails;
    @MockitoBean
    private ListRoutesFromAirportUseCase listRoutesFromAirport;
    @MockitoBean
    private SearchRoutesUseCase searchRoutes;
    @MockitoBean
    private DeleteRouteUseCase deleteRoute;
    @MockitoBean
    private RouteRepository routeRepository;
    @MockitoBean
    private ListActiveRoutesUseCase listActiveRoutes;
    @MockitoBean
    private SearchAlternativeRoutesUseCase searchAlternativeRoutes;

    @MockitoBean
    private ViewCompatibleRoutesUseCase viewCompatibleRoutes;
    @MockitoBean
    private CalculateFuelEfficiencyUseCase calculateFuelEfficiency;

    @MockitoBean
    private JwtTokenValidator tokenValidator;
    @MockitoBean
    private PeerClient peerClient;
    @MockitoBean
    private org.springframework.security.authentication.AuthenticationProvider authenticationProvider;

    @Test
    @WithMockUser(roles = "BACKOFFICE_OPERATOR")
    void ensureGeoJsonExportWorksForBackofficeOperator() throws Exception {
        byte[] content = "{\"type\":\"FeatureCollection\"}".getBytes();
        when(exportRouteNetwork.execute("geojson"))
                .thenReturn(new ExportedFile(content, "application/geo+json", "routes.geojson"));

        mockMvc.perform(get("/api/routes/export")
                        .param("format", "geojson"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/geo+json"))
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"routes.geojson\""))
                .andExpect(jsonPath("$.type").value("FeatureCollection"));
    }

    @Test
    @WithMockUser(roles = "ATCC")
    void ensureExportIsForbiddenForAtcc() throws Exception {
        mockMvc.perform(get("/api/routes/export")
                        .param("format", "geojson"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void ensureKmlExportWorksForAdmin() throws Exception {
        byte[] content = "<Placemark></Placemark>".getBytes();
        when(exportRouteNetwork.execute("kml"))
                .thenReturn(new ExportedFile(content, "application/vnd.google-earth.kml+xml", "routes.kml"));

        mockMvc.perform(get("/api/routes/export")
                        .param("format", "kml"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/vnd.google-earth.kml+xml"))
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"routes.kml\""))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Placemark")));
    }

    // Roles of Assignment 3: AUDITOR reads and changes nothing; FLIGHT_PLANNER does what ATCC does here

    @Test
    @WithMockUser(roles = "AUDITOR")
    void ensureAuditorCanReadTheExport() throws Exception {
        when(exportRouteNetwork.execute("geojson"))
                .thenReturn(new ExportedFile("{}".getBytes(), "application/geo+json", "routes.geojson"));

        mockMvc.perform(get("/api/routes/export").param("format", "geojson"))
                .andExpect(status().isOk());
    }

    @Test
    @WithMockUser(roles = "AUDITOR")
    void ensureAuditorCannotCreateOrDeleteRoutes() throws Exception {
        mockMvc.perform(post("/api/routes").contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/routes/LIS/OPO"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "FLIGHT_PLANNER")
    void ensureFlightPlannerInheritsWhatAtccCanDo() throws Exception {
        mockMvc.perform(delete("/api/routes/LIS/OPO"))
                .andExpect(result -> assertNotEquals(403, result.getResponse().getStatus()));
        mockMvc.perform(get("/api/routes/export").param("format", "geojson"))
                .andExpect(status().isForbidden());
    }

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
