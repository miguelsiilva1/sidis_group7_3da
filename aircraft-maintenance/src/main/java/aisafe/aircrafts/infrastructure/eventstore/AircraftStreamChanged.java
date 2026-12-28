package aisafe.aircrafts.infrastructure.eventstore;

import aisafe.aircrafts.domain.AircraftStream;

/** Published (in the process) after events of a stream were appended here, with the stream after them. */
public record AircraftStreamChanged(AircraftStream stream) {
}
