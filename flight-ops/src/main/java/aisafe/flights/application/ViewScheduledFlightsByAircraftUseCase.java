package aisafe.flights.application;

import aisafe.fleet.application.Fleet;
import aisafe.fleet.domain.AircraftNotFoundException;
import aisafe.flights.application.dtos.FlightResponse;
import aisafe.flights.application.dtos.FlightV3Response;
import aisafe.flights.domain.FlightStatus;
import aisafe.flights.domain.ScheduledFlight;
import aisafe.shared.application.UseCase;
import aisafe.shared.application.Versioned;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

@UseCase(readOnly = true)
public class ViewScheduledFlightsByAircraftUseCase {

    private static final Logger log = LoggerFactory.getLogger(ViewScheduledFlightsByAircraftUseCase.class);

    private final FlightsAcrossReplicas flightsAcrossReplicas;
    private final Fleet fleet;
    private final SagaStatePort sagaStatePort;

    @Autowired
    public ViewScheduledFlightsByAircraftUseCase(FlightsAcrossReplicas flightsAcrossReplicas,
                                                 Fleet fleet,
                                                 ObjectProvider<SagaStatePort> sagaStatePortProvider) {
        this(flightsAcrossReplicas, fleet,
                sagaStatePortProvider != null ? sagaStatePortProvider.getIfAvailable() : null);
    }

    public ViewScheduledFlightsByAircraftUseCase(FlightsAcrossReplicas flightsAcrossReplicas, Fleet fleet) {
        this(flightsAcrossReplicas, fleet, (SagaStatePort) null);
    }

    ViewScheduledFlightsByAircraftUseCase(FlightsAcrossReplicas flightsAcrossReplicas,
                                          Fleet fleet,
                                          SagaStatePort sagaStatePort) {
        this.flightsAcrossReplicas = flightsAcrossReplicas;
        this.fleet = fleet;
        this.sagaStatePort = sagaStatePort;
    }

    public List<FlightResponse> execute(String aircraftId) {
        return findFlights(aircraftId).stream()
                .map(FlightResponse::from)
                .toList();
    }

    public List<FlightV3Response> executeV3(String aircraftId) {
        List<ScheduledFlight> flights = findFlights(aircraftId);
        List<String> errorCandidateIds = flights.stream()
                .filter(f -> f.getId() != null && (f.getStatus() == FlightStatus.CANCELED || f.getStatus() == FlightStatus.PENDING))
                .map(f -> String.valueOf(f.getId()))
                .toList();
        Map<String, String> reasonsByFlightId = Map.of();
        if (sagaStatePort != null && !errorCandidateIds.isEmpty()) {
            try {
                reasonsByFlightId = sagaStatePort.findLastErrorsByFlightIds(errorCandidateIds);
            } catch (RuntimeException e) {
                // Keep v3 reads available with default status reasons even when the shared Saga DB is down.
                log.warn("Could not read Saga reasons for aircraft {} ({}); returning default v3 status reasons",
                        aircraftId, e.getMessage());
            }
        }
        Map<String, String> finalReasons = reasonsByFlightId;
        return flights.stream()
                .map(flight -> FlightV3Response.from(flight,
                        flight.getId() != null ? finalReasons.get(String.valueOf(flight.getId())) : null))
                .toList();
    }

    private List<ScheduledFlight> findFlights(String aircraftId) {
        String normalizedAircraftId = aircraftId.trim().toUpperCase();
        if (fleet.findAircraft(normalizedAircraftId).isEmpty()) {
            throw new AircraftNotFoundException(normalizedAircraftId);
        }
        return flightsAcrossReplicas.findAll().stream()
                .map(Versioned::value)
                .filter(flight -> flight.getAircraftRegistrationNumber().getNumber().equalsIgnoreCase(normalizedAircraftId))
                .sorted(Comparator.comparing(ScheduledFlight::getDepartureDateTime))
                .toList();
    }
}
