package aisafe.fleet.infrastructure.resilience;

import aisafe.fleet.domain.FleetUnavailableException;
import aisafe.fleet.domain.RouteConflictException;
import aisafe.fleet.domain.RouteInfo;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AirportsRoutesResilienceTest {

    private static AirportsRoutesResilience group7Resilience() {
        // Exact G = 7 values: 3 retry attempts, 50% threshold, 17-call window, 950 ms timeout
        return new AirportsRoutesResilience(3, 5, 2.0, 0.0, 50.0f, 17, 17, 30, 950, 10, 50);
    }

    @Test
    void retriesThreeTimesOnTransientFailure() {
        AirportsRoutesResilience resilience = group7Resilience();
        AtomicInteger attempts = new AtomicInteger();

        assertThrows(FleetUnavailableException.class, () -> resilience.execute(() -> {
            attempts.incrementAndGet();
            throw new FleetUnavailableException("down");
        }));

        assertEquals(3, attempts.get());
    }

    @Test
    void doesNotRetryOnDomainConflictAndDoesNotTripCircuit() {
        AirportsRoutesResilience resilience = group7Resilience();
        AtomicInteger attempts = new AtomicInteger();

        assertThrows(RouteConflictException.class, () -> resilience.execute(() -> {
            attempts.incrementAndGet();
            throw new RouteConflictException("inactive");
        }));

        assertEquals(1, attempts.get());
        assertEquals(CircuitBreaker.State.CLOSED, resilience.circuitState());
    }

    @Test
    void opensCircuitAtFiftyPercentFailureRateOverSeventeenCalls() {
        AirportsRoutesResilience resilience = new AirportsRoutesResilience(1, 5, 2.0, 0.0, 50.0f, 17, 17, 30, 950, 10, 50);

        for (int i = 0; i < 8; i++) {
            assertEquals("ok", resilience.execute(() -> "ok"));
        }
        assertEquals(CircuitBreaker.State.CLOSED, resilience.circuitState());

        for (int i = 0; i < 9; i++) {
            assertThrows(FleetUnavailableException.class, () -> resilience.execute(() -> {
                throw new FleetUnavailableException("boom");
            }));
        }

        // 9/17 = 52.9% >= 50% threshold -> circuit must be OPEN
        assertTrue(resilience.isCircuitOpen());
        assertEquals(CircuitBreaker.State.OPEN, resilience.circuitState());
        assertThrows(FleetUnavailableException.class, () -> resilience.execute(() -> "should-not-run"));
    }

    @Test
    void enforcesTimeoutAt950Ms() {
        AirportsRoutesResilience resilience = new AirportsRoutesResilience(1, 5, 2.0, 0.0, 50.0f, 17, 17, 30, 950, 10, 50);

        long start = System.currentTimeMillis();
        assertThrows(FleetUnavailableException.class, () -> resilience.execute(() -> {
            try {
                Thread.sleep(2500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "late";
        }));
        long elapsed = System.currentTimeMillis() - start;

        assertTrue(elapsed < 2000, "Expected timeout around 950 ms, took " + elapsed + " ms");
    }

    @Test
    void cachesLastKnownRouteAndMarksStaleOnFallback() {
        AirportsRoutesResilience resilience = group7Resilience();
        RouteInfo route = new RouteInfo("OPO", "LIS", "ACTIVE", 45, 100, 200.0, 300.0);

        assertFalse(resilience.getLastKnownRoute("OPO", "LIS").isPresent());
        assertFalse(resilience.consumeStaleFlag());

        resilience.cacheRoute("OPO", "LIS", route);
        Optional<RouteInfo> fallback = resilience.getLastKnownRoute("OPO", "LIS");

        assertTrue(fallback.isPresent());
        assertEquals(route, fallback.get());
        assertTrue(resilience.consumeStaleFlag());
    }

    @Test
    void propagatesObservationAndMdcIntoWorkerThread() {
        io.micrometer.observation.ObservationRegistry registry = io.micrometer.observation.ObservationRegistry.create();
        registry.observationConfig().observationHandler(ctx -> true);
        AirportsRoutesResilience resilience = new AirportsRoutesResilience(
                3, 5, 2.0, 0.0, 50.0f, 17, 17, 30, 950, 10, 50, null, registry);
        io.micrometer.observation.Observation parent = io.micrometer.observation.Observation.start("parent-sfo", registry);

        try (io.micrometer.observation.Observation.Scope scope = parent.openScope();
             org.slf4j.MDC.MDCCloseable mdc = org.slf4j.MDC.putCloseable("sagaId", "saga-trace-1")) {
            String[] seen = resilience.execute(() -> new String[]{
                    org.slf4j.MDC.get("sagaId"),
                    registry.getCurrentObservation() != null ? registry.getCurrentObservation().getContext().getName() : null
            });
            assertEquals("saga-trace-1", seen[0]);
            assertEquals("parent-sfo", seen[1]);
        } finally {
            parent.stop();
        }
    }
}
