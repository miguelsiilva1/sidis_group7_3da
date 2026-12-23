package aisafe.flights.infrastructure;

import aisafe.flights.application.ScheduleFlightUseCase;
import aisafe.flights.application.ViewScheduledFlightsByAircraftUseCase;
import aisafe.flights.application.dtos.FlightV3Response;
import aisafe.flights.application.dtos.ScheduleFlightRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.hateoas.CollectionModel;
import org.springframework.hateoas.EntityModel;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.linkTo;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.methodOn;

/**
 * Version 3 of the Flight Operations API (Group 7, variant A3): returns {@code status} as
 * {@code { code, reason, changedAt }} with renamed status codes. Version 2 ({@code /api/flights}
 * and {@code /api/v2/flights}) remains available with {@code Deprecation} and {@code Sunset} headers.
 */
@RestController
@RequestMapping("/api/v3/flights")
@Tag(name = "Flights v3", description = "Scheduled Flight Management API v3 (variant A3: status object)")
public class FlightV3Controller {

    private final ScheduleFlightUseCase scheduleFlight;
    private final ViewScheduledFlightsByAircraftUseCase viewScheduledFlightsByAircraft;

    public FlightV3Controller(ScheduleFlightUseCase scheduleFlight,
                              ViewScheduledFlightsByAircraftUseCase viewScheduledFlightsByAircraft) {
        this.scheduleFlight = scheduleFlight;
        this.viewScheduledFlightsByAircraft = viewScheduledFlightsByAircraft;
    }

    private EntityModel<FlightV3Response> toModel(FlightV3Response flight) {
        return EntityModel.of(flight,
                linkTo(methodOn(FlightV3Controller.class).scheduleFlight(null)).withRel("schedule"),
                linkTo(methodOn(FlightV3Controller.class).getScheduledFlightsByAircraft(flight.aircraftId())).withRel("aircraft-flights"));
    }

    @Operation(summary = "Assign aircraft to route (v3)", description = "Creates a scheduled flight via the SFO Saga and returns v3 status object.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Scheduled flight created successfully"),
            @ApiResponse(responseCode = "400", description = "Invalid schedule or business rule violation"),
            @ApiResponse(responseCode = "404", description = "Aircraft or route not found"),
            @ApiResponse(responseCode = "409", description = "Aircraft unavailable or route/slot rejected"),
            @ApiResponse(responseCode = "503", description = "Downstream service unavailable")
    })
    @PostMapping
    public ResponseEntity<EntityModel<FlightV3Response>> scheduleFlight(
            @Valid @RequestBody ScheduleFlightRequest request) {
        FlightV3Response response = FlightV3Response.from(scheduleFlight.execute(request));
        return ResponseEntity.status(HttpStatus.CREATED).body(toModel(response));
    }

    @Operation(summary = "View scheduled flights by aircraft (v3)", description = "Lists scheduled flights for a specific aircraft using v3 status object.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Scheduled flights retrieved successfully"),
            @ApiResponse(responseCode = "400", description = "Missing or invalid aircraft identifier"),
            @ApiResponse(responseCode = "404", description = "Aircraft not found")
    })
    @GetMapping
    public ResponseEntity<CollectionModel<EntityModel<FlightV3Response>>> getScheduledFlightsByAircraft(
            @RequestParam String aircraftId) {
        List<EntityModel<FlightV3Response>> flights = viewScheduledFlightsByAircraft.execute(aircraftId).stream()
                .map(FlightV3Response::from)
                .map(this::toModel)
                .toList();
        return ResponseEntity.ok(CollectionModel.of(flights,
                linkTo(methodOn(FlightV3Controller.class).getScheduledFlightsByAircraft(aircraftId)).withSelfRel()));
    }
}
