package aisafe.flightcopies.application;

import aisafe.aircrafts.domain.AircraftEvent;
import aisafe.aircrafts.domain.AircraftEvent.AircraftReleased;
import aisafe.aircrafts.domain.AircraftEvent.AircraftReservationRefused;
import aisafe.aircrafts.domain.AircraftEvent.AircraftReserved;
import aisafe.aircrafts.domain.AircraftEventStore;
import aisafe.aircrafts.domain.AircraftNotFoundException;
import aisafe.aircrafts.domain.AircraftSchedule;
import aisafe.aircrafts.domain.AircraftSchedule.Booking;
import aisafe.aircrafts.domain.AircraftStatus;
import aisafe.aircrafts.domain.AircraftStream;
import aisafe.aircrafts.domain.RegistrationNumber;
import aisafe.flightcopies.application.dtos.FlightCopyResponse;
import aisafe.flightcopies.application.dtos.RecordFlightCopyRequest;
import aisafe.flightcopies.domain.AircraftUnavailableForFlightException;
import aisafe.flightcopies.domain.FlightCopy;
import aisafe.flightcopies.domain.FlightCopyRepository;
import aisafe.flightcopies.domain.FlightCopyStatus;
import aisafe.shared.application.UseCase;
import aisafe.shared.domain.ConcurrencyException;
import aisafe.shared.domain.DomainException;

import java.util.List;
import java.util.Optional;

/**
 * Stores the copy of a flight sent by flight-ops (contract C4), which is also step T3 of the SFO
 * Saga: a new future flight reserves its aircraft, and a canceled one releases it (the
 * compensation of T3).
 *
 * <p>The reservation is decided on the aircraft's event stream, shared by the replicas, and kept
 * there as an event: {@code AircraftReserved}, or {@code AircraftReservationRefused} with the
 * reason (409), or 404 when the aircraft does not exist. The rules are those of
 * {@link AircraftSchedule}: the turnaround of 37 minutes, at most 4 flights a day (variant R1) and
 * no maintenance planned in the window, plus an aircraft inactive or under maintenance. A flight
 * already in the air or landed is recorded as reserved without these checks: it happened, and it
 * counts for the next ones.</p>
 *
 * <p>Idempotent: the decision is kept per flight, so the same command again (a repeated message)
 * gets the same answer and writes nothing. A release that arrives before its reservation is kept
 * too, so the late reservation is refused. Two flights asking for the same aircraft at once both
 * append with the version they read; the second is refused by the store, reads the stream again
 * and is decided against the first.</p>
 */
@UseCase
public class RecordFlightCopyUseCase {

    /**
     * Each refused append means another change of the aircraft was stored: with this many changes
     * at once, every one of them is decided (and the rest answered 412, which compensates).
     */
    private static final int ATTEMPTS = 10;

    private final FlightCopyRepository flightCopyRepository;
    private final AircraftEventStore eventStore;

    public RecordFlightCopyUseCase(FlightCopyRepository flightCopyRepository, AircraftEventStore eventStore) {
        this.flightCopyRepository = flightCopyRepository;
        this.eventStore = eventStore;
    }

    public FlightCopyResponse execute(RecordFlightCopyRequest request) {
        FlightCopy copy = new FlightCopy(
                request.id(),
                request.departureDateTime(),
                request.arrivalDateTime(),
                parseStatus(request.status()),
                request.originIataCode().trim().toUpperCase(),
                request.destinationIataCode().trim().toUpperCase(),
                new RegistrationNumber(request.aircraftRegistration().trim().toUpperCase()),
                request.version());

        Optional<FlightCopy> stored = flightCopyRepository.findById(copy.getId());
        if (stored.isPresent() && !copy.supersedes(stored.get())) {
            return FlightCopyResponse.from(stored.get()); // repeated or late: answered as before
        }
        scheduleAircraft(copy);
        return FlightCopyResponse.from(flightCopyRepository.save(copy));
    }

    /** Step T3 or its compensation, on the aircraft's stream; throws when the aircraft is refused. */
    private void scheduleAircraft(FlightCopy copy) {
        RegistrationNumber registration = copy.getAircraftRegistrationNumber();
        for (int attempt = 1; ; attempt++) {
            AircraftStream stream = eventStore.load(registration);
            Optional<AircraftEvent> decision = decide(stream, copy);
            if (decision.isEmpty()) {
                return;
            }
            try {
                eventStore.append(registration, stream.version(), List.of(decision.get()));
            } catch (ConcurrencyException e) {
                if (attempt == ATTEMPTS) {
                    throw e;
                }
                continue; // another change of this aircraft came first: decided again against it
            }
            if (decision.get() instanceof AircraftReservationRefused refused) {
                throw new AircraftUnavailableForFlightException(registration.getNumber(), refused.reason());
            }
            return;
        }
    }

    /** The event that records what this copy asks for, if any; throws when the answer is already known. */
    private static Optional<AircraftEvent> decide(AircraftStream stream, FlightCopy copy) {
        String registration = copy.getAircraftRegistrationNumber().getNumber();
        Optional<Booking> known = stream.exists() ? stream.state().schedule().booking(copy.getId()) : Optional.empty();
        if (copy.isCanceled()) {
            boolean holdsIt = known.map(b -> b.decision() == AircraftSchedule.Decision.RESERVED).orElse(true);
            return stream.exists() && holdsIt ? Optional.of(new AircraftReleased(copy.getId())) : Optional.empty();
        }
        if (!stream.exists()) {
            throw new AircraftNotFoundException("Aircraft not found: " + registration);
        }
        AircraftSchedule.Window window = new AircraftSchedule.Window(
                copy.getDepartureDateTime().toInstant(), copy.getArrivalDateTime().toInstant());
        boolean futureFlight = copy.getStatus() == FlightCopyStatus.SCHEDULED || copy.getStatus() == FlightCopyStatus.DELAYED;
        if (!futureFlight) {
            // In flight or landed: it happened, so it counts for the turnaround and the day, unchecked
            return known.isPresent() ? Optional.empty()
                    : Optional.of(new AircraftReserved(copy.getId(), window.start(), window.end()));
        }
        if (known.isPresent()) {
            return switch (known.get().decision()) {
                case RESERVED -> Optional.empty();
                case REFUSED -> throw new AircraftUnavailableForFlightException(registration, known.get().reason());
                case RELEASED -> throw new AircraftUnavailableForFlightException(registration,
                        "flight " + copy.getId() + " was released");
            };
        }
        AircraftStatus status = stream.state().status();
        Optional<String> refusal = status == AircraftStatus.INACTIVE || status == AircraftStatus.UNDER_MAINTENANCE
                ? Optional.of("its status is " + status)
                : stream.state().schedule().refusalFor(window);
        return Optional.of(refusal
                .<AircraftEvent>map(reason -> new AircraftReservationRefused(copy.getId(), window.start(), window.end(), reason))
                .orElseGet(() -> new AircraftReserved(copy.getId(), window.start(), window.end())));
    }

    private static FlightCopyStatus parseStatus(String status) {
        try {
            return FlightCopyStatus.valueOf(status.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new DomainException("Invalid flight status: " + status);
        }
    }
}
