package aisafe.flightops.infrastructure.saga;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class SagaMetricsTest {

    @Test
    void registersBothOutcomesAtStartupAndRecordsMetrics() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        SagaMetrics metrics = new SagaMetrics(registry);

        assertNotNull(registry.find("aisafe.saga.finished").tag("outcome", "completed").counter());
        assertNotNull(registry.find("aisafe.saga.finished").tag("outcome", "compensated").counter());
        assertEquals(0.0, registry.find("aisafe.saga.finished").tag("outcome", "completed").counter().count());
        assertEquals(0.0, registry.find("aisafe.saga.finished").tag("outcome", "compensated").counter().count());

        metrics.recordStarted();
        metrics.recordCompleted(Duration.ofMillis(120));
        metrics.recordStarted();
        metrics.recordCompensated(Duration.ofMillis(250));

        assertEquals(2.0, registry.find("aisafe.saga.started").counter().count());
        assertEquals(1.0, registry.find("aisafe.saga.finished").tag("outcome", "completed").counter().count());
        assertEquals(1.0, registry.find("aisafe.saga.finished").tag("outcome", "compensated").counter().count());
        assertEquals(2L, registry.find("aisafe.saga.duration").timer().count());
    }
}
