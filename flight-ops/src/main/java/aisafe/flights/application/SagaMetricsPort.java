package aisafe.flights.application;

import java.time.Duration;

/**
 * Port for recording SFO Saga metrics exposed to Prometheus (WP2):
 * started, finished (completed/compensated) and duration.
 */
public interface SagaMetricsPort {

    void recordStarted();

    void recordCompleted(Duration duration);

    void recordCompensated(Duration duration);
}
