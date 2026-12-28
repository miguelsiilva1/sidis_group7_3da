package aisafe.flights.infrastructure;

import aisafe.flightops.infrastructure.SecurityConfig;
import aisafe.flights.application.ImportFlightsUseCase;
import aisafe.flights.application.ScheduleFlightUseCase;
import aisafe.flights.application.ViewScheduledFlightsByAircraftUseCase;
import aisafe.flights.application.dtos.FlightResponse;
import aisafe.flights.application.dtos.FlightStatusV3;
import aisafe.flights.application.dtos.FlightV3Response;
import aisafe.flights.domain.FlightStatus;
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
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({FlightController.class, FlightV3Controller.class})
@Import({SecurityConfig.class, JwtAuthenticationFilter.class})
@AutoConfigureMockMvc
class FlightV3ControllerTest {

    private static final String BODY = """
            {"aircraftId":"CS-TPA","originIataCode":"OPO","destinationIataCode":"LIS",
             "departureDateTime":"2026-12-22T10:00:00Z","arrivalDateTime":"2026-12-22T12:00:00Z"}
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
    private JwtTokenValidator jwtTokenValidator;
    @MockitoBean
    private PeerClient peerClient;

    private static final OffsetDateTime CHANGED_AT = OffsetDateTime.parse("2026-12-22T09:15:30Z");

    private static FlightResponse sampleFlight(FlightStatus status) {
        return new FlightResponse(1L, "CS-TPA", "OPO", "LIS",
                OffsetDateTime.parse("2026-12-22T10:00:00Z"),
                OffsetDateTime.parse("2026-12-22T12:00:00Z"),
                status);
    }

    private static FlightV3Response sampleV3Flight(FlightStatus status, String sagaReason) {
        return new FlightV3Response(1L, "CS-TPA", "OPO", "LIS",
                OffsetDateTime.parse("2026-12-22T10:00:00Z"),
                OffsetDateTime.parse("2026-12-22T12:00:00Z"),
                FlightStatusV3.from(status, CHANGED_AT, sagaReason));
    }

    @Test
    @WithMockUser(roles = "FLIGHT_PLANNER")
    void v3PostReturnsStatusObjectWithRenamedCodeAndPersistedTimestamp() throws Exception {
        when(scheduleFlight.executeV3(any())).thenReturn(sampleV3Flight(FlightStatus.SCHEDULED, null));

        mockMvc.perform(post("/api/v3/flights").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist(FlightController.DEPRECATION_HEADER))
                .andExpect(jsonPath("$.status.code").value("CONFIRMED"))
                .andExpect(jsonPath("$.status.reason").isNotEmpty())
                .andExpect(jsonPath("$.status.changedAt").value("2026-12-22T09:15:30Z"));
    }

    @Test
    @WithMockUser(roles = "AUDITOR")
    void v3GetReturnsStatusObjectWithSagaLastErrorWhenPresent() throws Exception {
        when(viewScheduledFlightsByAircraft.executeV3("CS-TPA"))
                .thenReturn(List.of(sampleV3Flight(FlightStatus.CANCELED, "NO_SLOT_AVAILABLE")));

        mockMvc.perform(get("/api/v3/flights?aircraftId=CS-TPA"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$._embedded.flightV3ResponseList[0].status.code").value("ABORTED"))
                .andExpect(jsonPath("$._embedded.flightV3ResponseList[0].status.reason").value("NO_SLOT_AVAILABLE"))
                .andExpect(jsonPath("$._embedded.flightV3ResponseList[0].status.changedAt").value("2026-12-22T09:15:30Z"));
    }

    @Test
    @WithMockUser(roles = "AUDITOR")
    void v2EndpointsRemainAvailableWithRfc9745DeprecationAndSunsetHeaders() throws Exception {
        when(viewScheduledFlightsByAircraft.execute("CS-TPA")).thenReturn(List.of(sampleFlight(FlightStatus.SCHEDULED)));

        for (String path : new String[]{"/api/flights?aircraftId=CS-TPA", "/api/v2/flights?aircraftId=CS-TPA"}) {
            mockMvc.perform(get(path))
                    .andExpect(status().isOk())
                    .andExpect(header().string(FlightController.DEPRECATION_HEADER, FlightController.DEPRECATION_DATE))
                    .andExpect(header().string(FlightController.SUNSET_HEADER, FlightController.SUNSET_DATE))
                    .andExpect(header().string("Link", FlightController.SUCCESSOR_LINK))
                    .andExpect(jsonPath("$._embedded.flightResponseList[0].status").value("SCHEDULED"));
        }
    }

    @Test
    @WithMockUser(roles = "FLIGHT_PLANNER")
    void v2ImportAndErrorResponsesAlsoCarryRfc9745DeprecationAndSunsetHeaders() throws Exception {
        // Forbidden (403) on /api/v2/flights/import
        mockMvc.perform(post("/api/v2/flights/import"))
                .andExpect(status().isForbidden())
                .andExpect(header().string(FlightController.DEPRECATION_HEADER, FlightController.DEPRECATION_DATE))
                .andExpect(header().string(FlightController.SUNSET_HEADER, FlightController.SUNSET_DATE))
                .andExpect(header().string("Link", FlightController.SUCCESSOR_LINK));

        // 400 Bad Request on missing aircraftId query parameter
        mockMvc.perform(get("/api/v2/flights"))
                .andExpect(status().isBadRequest())
                .andExpect(header().string(FlightController.DEPRECATION_HEADER, FlightController.DEPRECATION_DATE))
                .andExpect(header().string(FlightController.SUNSET_HEADER, FlightController.SUNSET_DATE))
                .andExpect(header().string("Link", FlightController.SUCCESSOR_LINK));
    }

    @Test
    @WithMockUser(roles = "BACKOFFICE_OPERATOR")
    void v2ImportSuccessCarriesRfc9745DeprecationAndSunsetHeaders() throws Exception {
        aisafe.shared.application.dtos.BulkImportResult<String> result = new aisafe.shared.application.dtos.BulkImportResult<>();
        result.addSuccess("ok");
        when(importFlightsUseCase.execute(any())).thenReturn(result);

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/v2/flights/import")
                        .file(new org.springframework.mock.web.MockMultipartFile("file", "flights.csv", "text/csv", "a,b\n".getBytes())))
                .andExpect(status().isCreated())
                .andExpect(header().string(FlightController.DEPRECATION_HEADER, FlightController.DEPRECATION_DATE))
                .andExpect(header().string(FlightController.SUNSET_HEADER, FlightController.SUNSET_DATE))
                .andExpect(header().string("Link", FlightController.SUCCESSOR_LINK));
    }
}
