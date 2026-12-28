package aisafe.flightops.infrastructure.saga;

import aisafe.flights.application.SagaMetricsPort;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Publishes SFO Saga metrics to Micrometer/Prometheus matching {@code deploy/observability/alerts.yml}:
 * <ul>
 *   <li>{@code aisafe_saga_started_total}</li>
 *   <li>{@code aisafe_saga_finished_total{outcome="completed"}} and {@code {outcome="compensated"}}
 *       (both registered at startup so the very first compensation triggers the ratio alert)</li>
 *   <li>{@code aisafe_saga_duration_seconds} (histogram)</li>
 * </ul>
 */
@Component
public class SagaMetrics implements SagaMetricsPort {

    private final Counter started;
    private final Counter completed;
    private final Counter compensated;
    private final Timer duration;

    public SagaMetrics(MeterRegistry registry) {
        this.started = Counter.builder("aisafe.saga.started")
                .description("Total SFO Sagas started")
                .register(registry);
        this.completed = Counter.builder("aisafe.saga.finished")
                .description("Total SFO Sagas finished")
                .tag("outcome", "completed")
                .register(registry);
        this.compensated = Counter.builder("aisafe.saga.finished")
                .description("Total SFO Sagas finished")
                .tag("outcome", "compensated")
                .register(registry);
        this.duration = Timer.builder("aisafe.saga.duration")
                .description("Duration of SFO Sagas")
                .publishPercentileHistogram()
                .register(registry);
    }

    @Override
    public void recordStarted() {
        started.increment();
    }

    @Override
    public void recordCompleted(Duration elapsed) {
        completed.increment();
        if (elapsed != null && !elapsed.isNegative()) {
            duration.record(elapsed);
        }
    }

    @Override
    public void recordCompensated(Duration elapsed) {
        compensated.increment();
        if (elapsed != null && !elapsed.isNegative()) {
            duration.record(elapsed);
        }
    }
}
