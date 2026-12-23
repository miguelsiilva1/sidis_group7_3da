package aisafe.flights.application;

import aisafe.fleet.application.Fleet;
import aisafe.fleet.domain.AircraftNotFoundException;
import aisafe.flights.application.dtos.FlightResponse;
import aisafe.flights.application.dtos.FlightV3Response;
import aisafe.flights.domain.ScheduledFlight;
import aisafe.shared.application.UseCase;
import aisafe.shared.application.Versioned;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Comparator;
import java.util.List;

@UseCase(readOnly = true)
public class ViewScheduledFlightsByAircraftUseCase {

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
        return findFlights(aircraftId).stream()
                .map(flight -> {
                    String sagaReason = (sagaStatePort != null && flight.getId() != null)
                            ? sagaStatePort.findLastErrorByFlightId(String.valueOf(flight.getId())).orElse(null)
                            : null;
                    return FlightV3Response.from(flight, sagaReason);
                })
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
