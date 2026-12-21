package aisafe.flights.domain;

/**
 * Steps of the "Schedule Flight Operation" (SFO) Saga:
 * <ul>
 *   <li>T1 (compensable): create flight operation in PENDING state (flight-ops)</li>
 *   <li>T2 (compensable): check route &amp; airport certifications and reserve departure slot (airports-routes)</li>
 *   <li>T3 (compensable/pivot): reserve aircraft with 37 min turnaround, maintenance check and R1 daily limit (aircraft-maintenance)</li>
 *   <li>T4 (retriable): mark flight operation as SCHEDULED (flight-ops)</li>
 * </ul>
 */
public enum SagaStep {
    T1_PENDING,
    T2_SLOT_RESERVED,
    T3_AIRCRAFT_RESERVED,
    T4_SCHEDULED,
    COMPENSATE_T3,
    COMPENSATE_T2,
    COMPENSATE_T1
}
