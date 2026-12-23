package aisafe.fleet.infrastructure.resilience;

import aisafe.fleet.domain.FleetUnavailableException;
import aisafe.fleet.domain.RouteInfo;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.timelimiter.TimeLimiter;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import io.micrometer.context.ContextSnapshot;
import io.micrometer.context.ContextSnapshotFactory;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * WP3 resilience wrapper for calls from {@code flight-ops} to {@code airports-routes}, using the
 * mandatory parameters for Group G = 7 (Table 1):
 * <ul>
 *   <li>Retry: max 3 attempts with exponential backoff and jitter (only transient failures)</li>
 *   <li>Circuit Breaker: 50% failure rate threshold over a sliding window of 17 calls</li>
 *   <li>Timeout: 950 ms</li>
 *   <li>Bulkhead: semaphore bulkhead limiting concurrent calls</li>
 *   <li>Fallback: query reads return the last known route marked stale; commands fail with 503</li>
 * </ul>
 */
@Component
public class AirportsRoutesResilience {

    private static final Logger log = LoggerFactory.getLogger(AirportsRoutesResilience.class);
    private static final ContextSnapshotFactory CONTEXT_SNAPSHOT_FACTORY = ContextSnapshotFactory.builder().build();

    private final CircuitBreaker circuitBreaker;
    private final Retry retry;
    private final TimeLimiter timeLimiter;
    private final Bulkhead bulkhead;
    private final ExecutorService executor;
    private final ObservationRegistry observationRegistry;
    private final ConcurrentHashMap<String, RouteInfo> lastKnownRoutes = new ConcurrentHashMap<>();
    private final ThreadLocal<Boolean> staleUsedInCurrentRequest = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private final ThreadLocal<Boolean> readRequest = ThreadLocal.withInitial(() -> Boolean.FALSE);

    @Autowired
    public AirportsRoutesResilience(
            @Value("${aisafe.resilience.airports-routes.retry.max-attempts:3}") int retryMaxAttempts,
            @Value("${aisafe.resilience.airports-routes.retry.initial-wait-ms:100}") long retryInitialWaitMs,
            @Value("${aisafe.resilience.airports-routes.retry.multiplier:2.0}") double retryMultiplier,
            @Value("${aisafe.resilience.airports-routes.retry.randomization-factor:0.5}") double retryJitter,
            @Value("${aisafe.resilience.airports-routes.circuit-breaker.failure-rate-threshold:50}") float failureRateThreshold,
            @Value("${aisafe.resilience.airports-routes.circuit-breaker.sliding-window-size:17}") int slidingWindowSize,
            @Value("${aisafe.resilience.airports-routes.circuit-breaker.minimum-number-of-calls:17}") int minimumNumberOfCalls,
            @Value("${aisafe.resilience.airports-routes.circuit-breaker.wait-open-seconds:30}") long waitOpenSeconds,
            @Value("${aisafe.resilience.airports-routes.timeout-ms:950}") long timeoutMs,
            @Value("${aisafe.resilience.airports-routes.bulkhead.max-concurrent-calls:10}") int maxConcurrentCalls,
            @Value("${aisafe.resilience.airports-routes.bulkhead.max-wait-ms:100}") long maxWaitMs,
            ObjectProvider<MeterRegistry> meterRegistryProvider,
            ObjectProvider<ObservationRegistry> observationRegistryProvider) {
        this(retryMaxAttempts, retryInitialWaitMs, retryMultiplier, retryJitter, failureRateThreshold,
                slidingWindowSize, minimumNumberOfCalls, waitOpenSeconds, timeoutMs, maxConcurrentCalls, maxWaitMs,
                meterRegistryProvider != null ? meterRegistryProvider.getIfAvailable() : null,
                observationRegistryProvider != null ? observationRegistryProvider.getIfAvailable() : null);
    }

    public AirportsRoutesResilience(
            int retryMaxAttempts, long retryInitialWaitMs, double retryMultiplier, double retryJitter,
            float failureRateThreshold, int slidingWindowSize, int minimumNumberOfCalls, long waitOpenSeconds,
            long timeoutMs, int maxConcurrentCalls, long maxWaitMs) {
        this(retryMaxAttempts, retryInitialWaitMs, retryMultiplier, retryJitter, failureRateThreshold,
                slidingWindowSize, minimumNumberOfCalls, waitOpenSeconds, timeoutMs, maxConcurrentCalls, maxWaitMs,
                (MeterRegistry) null, (ObservationRegistry) null);
    }

    AirportsRoutesResilience(
            int retryMaxAttempts, long retryInitialWaitMs, double retryMultiplier, double retryJitter,
            float failureRateThreshold, int slidingWindowSize, int minimumNumberOfCalls, long waitOpenSeconds,
            long timeoutMs, int maxConcurrentCalls, long maxWaitMs, MeterRegistry meterRegistry) {
        this(retryMaxAttempts, retryInitialWaitMs, retryMultiplier, retryJitter, failureRateThreshold,
                slidingWindowSize, minimumNumberOfCalls, waitOpenSeconds, timeoutMs, maxConcurrentCalls, maxWaitMs,
                meterRegistry, null);
    }

    AirportsRoutesResilience(
            int retryMaxAttempts, long retryInitialWaitMs, double retryMultiplier, double retryJitter,
            float failureRateThreshold, int slidingWindowSize, int minimumNumberOfCalls, long waitOpenSeconds,
            long timeoutMs, int maxConcurrentCalls, long maxWaitMs, MeterRegistry meterRegistry,
            ObservationRegistry observationRegistry) {
        this.observationRegistry = observationRegistry;

        CircuitBreakerConfig cbConfig = CircuitBreakerConfig.custom()
                .failureRateThreshold(failureRateThreshold)
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(slidingWindowSize)
                .minimumNumberOfCalls(minimumNumberOfCalls)
                .waitDurationInOpenState(Duration.ofSeconds(waitOpenSeconds))
                .permittedNumberOfCallsInHalfOpenState(3)
                .recordExceptions(FleetUnavailableException.class, TimeoutException.class)
                .build();
        CircuitBreakerRegistry cbRegistry = CircuitBreakerRegistry.of(cbConfig);
        this.circuitBreaker = cbRegistry.circuitBreaker("airports-routes");
        if (meterRegistry != null) {
            TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(cbRegistry).bindTo(meterRegistry);
        }
        this.circuitBreaker.getEventPublisher().onStateTransition(event ->
                log.warn("Circuit breaker 'airports-routes' transitioned: {}", event.getStateTransition()));

        RetryConfig retryConfig = RetryConfig.custom()
                .maxAttempts(retryMaxAttempts)
                .intervalFunction(IntervalFunction.ofExponentialRandomBackoff(
                        Duration.ofMillis(retryInitialWaitMs), retryMultiplier, retryJitter))
                .retryExceptions(FleetUnavailableException.class, TimeoutException.class)
                .build();
        this.retry = Retry.of("airports-routes", retryConfig);

        TimeLimiterConfig timeLimiterConfig = TimeLimiterConfig.custom()
                .timeoutDuration(Duration.ofMillis(timeoutMs))
                .cancelRunningFuture(true)
                .build();
        this.timeLimiter = TimeLimiter.of("airports-routes", timeLimiterConfig);

        BulkheadConfig bulkheadConfig = BulkheadConfig.custom()
                .maxConcurrentCalls(maxConcurrentCalls)
                .maxWaitDuration(Duration.ofMillis(maxWaitMs))
                .build();
        this.bulkhead = Bulkhead.of("airports-routes", bulkheadConfig);

        this.executor = Executors.newVirtualThreadPerTaskExecutor();
    }

    /**
     * Executes a call to {@code airports-routes} guarded by Timeout, Bulkhead, Circuit Breaker and Retry.
     * Transient errors become {@link FleetUnavailableException} (HTTP 503); domain errors (404, 409) pass
     * through immediately without retry and without tripping the circuit breaker.
     */
    public <T> T execute(Supplier<T> call) {
        // Propagate Micrometer Observation / OpenTelemetry trace context (so T2 stays in the caller's trace)
        // along with MDC fields (sagaId, correlationId, nodeId) onto the TimeLimiter virtual thread.
        ContextSnapshot snapshot = CONTEXT_SNAPSHOT_FACTORY.captureAll();
        Observation currentObservation = observationRegistry != null ? observationRegistry.getCurrentObservation() : null;
        Map<String, String> mdcContext = MDC.getCopyOfContextMap();
        Supplier<T> withContext = () -> {
            Map<String, String> previous = MDC.getCopyOfContextMap();
            if (mdcContext != null) {
                MDC.setContextMap(mdcContext);
            } else {
                MDC.clear();
            }
            try (ContextSnapshot.Scope ignored = snapshot.setThreadLocals();
                 Observation.Scope obsScope = currentObservation != null ? currentObservation.openScope() : null) {
                return call.get();
            } finally {
                if (previous != null) {
                    MDC.setContextMap(previous);
                } else {
                    MDC.clear();
                }
            }
        };
        Callable<T> withTimeout = () -> timeLimiter.executeFutureSupplier(
                () -> CompletableFuture.supplyAsync(withContext, executor));
        Callable<T> withBulkhead = Bulkhead.decorateCallable(bulkhead, withTimeout);
        Callable<T> withCircuitBreaker = CircuitBreaker.decorateCallable(circuitBreaker, withBulkhead);
        Callable<T> withRetry = Retry.decorateCallable(retry, withCircuitBreaker);

        try {
            return withRetry.call();
        } catch (FleetUnavailableException e) {
            throw e;
        } catch (CompletionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof FleetUnavailableException fue) {
                throw fue;
            }
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new FleetUnavailableException("airports-routes is not available, try again.");
        } catch (CallNotPermittedException e) {
            throw new FleetUnavailableException("airports-routes circuit breaker is OPEN, try again later.");
        } catch (BulkheadFullException e) {
            throw new FleetUnavailableException("airports-routes bulkhead is full, try again later.");
        } catch (TimeoutException e) {
            throw new FleetUnavailableException("airports-routes timed out.");
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new FleetUnavailableException("airports-routes is not available, try again.");
        }
    }

    public void executeVoid(Runnable call) {
        execute(() -> {
            call.run();
            return null;
        });
    }

    public void cacheRoute(String origin, String destination, RouteInfo info) {
        if (info != null) {
            lastKnownRoutes.put(routeKey(origin, destination), info);
        }
    }

    public Optional<RouteInfo> getLastKnownRoute(String origin, String destination) {
        RouteInfo cached = lastKnownRoutes.get(routeKey(origin, destination));
        if (cached != null) {
            staleUsedInCurrentRequest.set(Boolean.TRUE);
        }
        return Optional.ofNullable(cached);
    }

    public boolean isCircuitOpen() {
        CircuitBreaker.State state = circuitBreaker.getState();
        return state == CircuitBreaker.State.OPEN || state == CircuitBreaker.State.FORCED_OPEN;
    }

    public CircuitBreaker.State circuitState() {
        return circuitBreaker.getState();
    }

    public boolean consumeStaleFlag() {
        boolean used = Boolean.TRUE.equals(staleUsedInCurrentRequest.get());
        staleUsedInCurrentRequest.remove();
        return used;
    }

    public void setReadRequest(boolean isRead) {
        if (isRead) {
            readRequest.set(Boolean.TRUE);
        } else {
            readRequest.remove();
        }
    }

    public boolean isReadRequest() {
        return Boolean.TRUE.equals(readRequest.get());
    }

    public void clearStaleFlag() {
        staleUsedInCurrentRequest.remove();
        readRequest.remove();
    }

    CircuitBreaker circuitBreaker() {
        return circuitBreaker;
    }

    private static String routeKey(String origin, String destination) {
        return origin.trim().toUpperCase() + "-" + destination.trim().toUpperCase();
    }
}
