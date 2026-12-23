package aisafe.aircrafts.infrastructure;

import aisafe.aircrafts.application.ViewAircraftHistoryUseCase;
import aisafe.aircrafts.application.ViewAircraftStateUseCase;
import aisafe.aircrafts.application.dtos.AircraftEventResponse;
import aisafe.aircrafts.application.dtos.AircraftStateResponse;
import aisafe.aircrafts.domain.RegistrationNumber;
import aisafe.aircrafts.infrastructure.eventstore.AircraftTableProjection;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** The aircraft's event stream (Assignment 3, WP1 c): its past states, its history, its projection. */
@RestController
@RequestMapping("/api/v3/aircraft")
@Tag(name = "Aircraft events", description = "Event Sourcing of the aircraft - Assignment 3")
public class AircraftEventSourcingController {

    private final ViewAircraftStateUseCase viewState;
    private final ViewAircraftHistoryUseCase viewHistory;
    private final AircraftTableProjection projection;

    public AircraftEventSourcingController(ViewAircraftStateUseCase viewState, ViewAircraftHistoryUseCase viewHistory,
                                           AircraftTableProjection projection) {
        this.viewState = viewState;
        this.viewHistory = viewHistory;
        this.projection = projection;
    }

    @Operation(summary = "State of an aircraft at an instant",
            description = "Replays the aircraft's events up to that instant, from the latest snapshot before it. Without at, now.")
    @GetMapping("/{registration}/state")
    public ResponseEntity<AircraftStateResponse> state(
            @PathVariable String registration,
            @Parameter(description = "ISO-8601 instant, e.g. 2026-12-23T10:15:30Z")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant at) {
        return ResponseEntity.ok(viewState.execute(new RegistrationNumber(registration), at));
    }

    @Operation(summary = "Events of an aircraft",
            description = "Every event of the aircraft's stream, oldest first, with the principal that caused it (audit trail).")
    @GetMapping("/{registration}/events")
    public ResponseEntity<List<AircraftEventResponse>> events(@PathVariable String registration) {
        return ResponseEntity.ok(viewHistory.execute(new RegistrationNumber(registration)));
    }

    @Operation(summary = "Rebuild this replica's aircraft projection",
            description = "Empties the aircraft table of the replica that answers and replays every event of the store.")
    @PostMapping("/projections/rebuild")
    public ResponseEntity<Map<String, Long>> rebuild() {
        return ResponseEntity.ok(Map.of("aircraft", projection.rebuild()));
    }
}
