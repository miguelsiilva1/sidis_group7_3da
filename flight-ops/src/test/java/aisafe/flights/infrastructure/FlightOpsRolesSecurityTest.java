package aisafe.flights.infrastructure;

import aisafe.flightops.infrastructure.SecurityConfig;
import aisafe.flights.application.GenerateFlightUtilizationReportUseCase;
import aisafe.flights.application.ImportFlightsUseCase;
import aisafe.flights.application.ScheduleFlightUseCase;
import aisafe.flights.application.ViewScheduledFlightsByAircraftUseCase;
import aisafe.flights.application.dtos.FlightResponse;
import aisafe.flights.domain.FlightStatus;
import aisafe.shared.domain.PaginatedResult;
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

import java.time.OffsetDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({FlightController.class, FlightUtilizationController.class})
@Import({SecurityConfig.class, JwtAuthenticationFilter.class})
@AutoConfigureMockMvc
class FlightOpsRolesSecurityTest {

    private static final String SCHEDULE_BODY = """
            {"aircraftId":"CS-TPA","originIataCode":"OPO","destinationIataCode":"LIS",
             "departureDateTime":"2026-06-15T10:00:00Z","arrivalDateTime":"2026-06-15T12:00:00Z"}
            """;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ScheduleFlightUseCase scheduleFlight;
    @MockitoBean
    private ViewScheduledFlightsByAircraftUseCase viewScheduledFlightsByAircraft;
    @MockitoBean
    private ImportFlightsUseCase importFlightsUseCase;
    @MockitoBean
    private GenerateFlightUtilizationReportUseCase generateFlightUtilizationReport;
    @MockitoBean
    private JwtTokenValidator jwtTokenValidator;
    @MockitoBean
    private PeerClient peerClient;

    @Test
    @WithMockUser(roles = "FLIGHT_PLANNER")
    void flightPlannerCanScheduleAndListFlights() throws Exception {
        FlightResponse response = sampleFlight();
        when(scheduleFlight.execute(any())).thenReturn(response);
        when(viewScheduledFlightsByAircraft.execute("CS-TPA")).thenReturn(List.of(response));

        mockMvc.perform(post("/api/flights").contentType(MediaType.APPLICATION_JSON).content(SCHEDULE_BODY))
                .andExpect(status().isCreated());
        mockMvc.perform(get("/api/flights?aircraftId=CS-TPA"))
                .andExpect(status().isOk());
    }

    @Test
    @WithMockUser(roles = "FLIGHT_PLANNER")
    void flightPlannerCannotReadBackofficeUtilizationReport() throws Exception {
        mockMvc.perform(get("/api/flights/reports/utilization"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v2/flights/import"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "AUDITOR")
    void auditorCanReadEverythingButCannotWrite() throws Exception {
        when(viewScheduledFlightsByAircraft.execute("CS-TPA")).thenReturn(List.of(sampleFlight()));
        when(generateFlightUtilizationReport.execute(any(), any(), anyInt(), anyInt()))
                .thenReturn(new PaginatedResult<>(List.of(), 0L));

        mockMvc.perform(get("/api/flights?aircraftId=CS-TPA"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/flights/reports/utilization"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/flights").contentType(MediaType.APPLICATION_JSON).content(SCHEDULE_BODY))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v2/flights/import"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "MAINTENANCE_ENGINEER")
    void maintenanceEngineerHasNoAccessToFlightOpsEndpoints() throws Exception {
        mockMvc.perform(get("/api/flights?aircraftId=CS-TPA"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/flights").contentType(MediaType.APPLICATION_JSON).content(SCHEDULE_BODY))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/flights/reports/utilization"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v2/flights/import"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "BACKOFFICE_OPERATOR")
    void backofficeOperatorIsAuthorizedOnV2Import() throws Exception {
        aisafe.shared.application.dtos.BulkImportResult<String> result = new aisafe.shared.application.dtos.BulkImportResult<>();
        result.addSuccess("ok");
        when(importFlightsUseCase.execute(any())).thenReturn(result);

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/v2/flights/import")
                        .file(new org.springframework.mock.web.MockMultipartFile("file", "flights.csv", "text/csv", "a,b\n".getBytes())))
                .andExpect(status().isCreated());
    }

    private static FlightResponse sampleFlight() {
        return new FlightResponse(1L, "CS-TPA", "OPO", "LIS",
                OffsetDateTime.parse("2026-06-15T10:00:00Z"),
                OffsetDateTime.parse("2026-06-15T12:00:00Z"),
                FlightStatus.SCHEDULED);
    }
}
