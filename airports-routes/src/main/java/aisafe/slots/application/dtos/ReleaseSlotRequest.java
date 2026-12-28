package aisafe.slots.application.dtos;

import jakarta.validation.constraints.NotBlank;

/**
 * Compensation of step T2 of the SFO Saga: releases the departure slot held by a flight operation.
 *
 * @param flightOperationId the flight operation whose slot must be released
 */
public record ReleaseSlotRequest(@NotBlank String flightOperationId) {
}
