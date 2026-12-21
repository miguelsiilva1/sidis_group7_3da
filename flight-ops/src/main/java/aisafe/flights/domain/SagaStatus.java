package aisafe.flights.domain;

/**
 * Lifecycle state of a "Schedule Flight Operation" (SFO) Saga instance.
 */
public enum SagaStatus {
    IN_PROGRESS,
    COMPENSATING,
    COMPLETED,
    COMPENSATED
}
