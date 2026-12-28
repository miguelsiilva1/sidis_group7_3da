package aisafe.flightops.infrastructure.saga;

import aisafe.fleet.application.Fleet;
import aisafe.fleet.domain.RouteConflictException;
import aisafe.flights.application.SlotReservationPort;
import aisafe.flights.domain.FlightStatus;
import aisafe.flights.domain.IataCode;
import aisafe.flights.domain.RegistrationNumber;
import aisafe.flights.domain.SagaStatus;
import aisafe.flights.domain.SagaStep;
import aisafe.flights.domain.ScheduledFlight;
import aisafe.flights.domain.ScheduledFlightRepository;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.beans.factory.ObjectProvider;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SagaRecoveryServiceTest {

    private static SagaInstance staleSaga() {
        OffsetDateTime dep = OffsetDateTime.of(2026, 12, 22, 10, 0, 0, 0, ZoneOffset.UTC);
        SagaInstance saga = new SagaInstance();
        saga.setSagaId("saga-1");
        saga.setFlightId("42");
        saga.setAircraftRegistration("CS-TPA");
        saga.setAircraftModel("A320");
        saga.setOriginIataCode("OPO");
        saga.setDestinationIataCode("LIS");
        saga.setDepartureDateTime(dep);
        saga.setArrivalDateTime(dep.plusHours(2));
        saga.setStatus(SagaStatus.IN_PROGRESS);
        saga.setCurrentStep(SagaStep.T3_AIRCRAFT_RESERVED);
        saga.setT2SlotReserved(true);
        saga.setT3AircraftReserved(true);
        saga.setVersion(5L);
        saga.setCreatedAt(dep.minusMinutes(5));
        saga.setUpdatedAt(dep.minusMinutes(5));
        return saga;
    }

    @Test
    @SuppressWarnings("unchecked")
    void compensatesT3ThenT2ThenT1UsingFlightVersion() {
        SagaInstanceRepository sagaRepo = mock(SagaInstanceRepository.class);
        ScheduledFlightRepository flightRepo = mock(ScheduledFlightRepository.class);
        Fleet fleet = mock(Fleet.class);
        SlotReservationPort slots = mock(SlotReservationPort.class);
        ObjectProvider<SlotReservationPort> slotProvider = mock(ObjectProvider.class);
        when(slotProvider.getIfAvailable()).thenReturn(slots);

        SagaInstance saga = staleSaga();
        ScheduledFlight flight = new ScheduledFlight(
                42L, saga.getDepartureDateTime(), saga.getArrivalDateTime(),
                FlightStatus.PENDING, new IataCode("OPO"), new IataCode("LIS"),
                new RegistrationNumber("CS-TPA"), 1L);
        when(flightRepo.findById(42L)).thenReturn(Optional.of(flight));

        SagaRecoveryService service = new SagaRecoveryService(sagaRepo, flightRepo, fleet, slotProvider, 30);
        service.compensate(saga);

        InOrder order = inOrder(fleet, slots, flightRepo);
        order.verify(fleet).sendFlightToAircraft(argThat(c -> "CANCELED".equals(c.status()) && c.version() == 2L));
        order.verify(slots).releaseSlot("42");
        order.verify(flightRepo).save(argThat(f -> f.getStatus() == FlightStatus.CANCELED));

        assertEquals(SagaStatus.COMPENSATED, saga.getStatus());
        assertFalse(saga.isT3AircraftReserved());
        assertFalse(saga.isT2SlotReserved());
        assertEquals(1, saga.getRecoveryAttempts());
    }

    @Test
    @SuppressWarnings("unchecked")
    void keepsCompensatingStateWhenReleaseSlotFails() {
        SagaInstanceRepository sagaRepo = mock(SagaInstanceRepository.class);
        ScheduledFlightRepository flightRepo = mock(ScheduledFlightRepository.class);
        Fleet fleet = mock(Fleet.class);
        SlotReservationPort slots = mock(SlotReservationPort.class);
        ObjectProvider<SlotReservationPort> slotProvider = mock(ObjectProvider.class);
        when(slotProvider.getIfAvailable()).thenReturn(slots);

        SagaInstance saga = staleSaga();
        saga.setT3AircraftReserved(false);
        when(flightRepo.findById(42L)).thenReturn(Optional.empty());
        doThrow(new RuntimeException("broker down")).when(slots).releaseSlot("42");

        SagaRecoveryService service = new SagaRecoveryService(sagaRepo, flightRepo, fleet, slotProvider, 30);
        service.compensate(saga);

        assertEquals(SagaStatus.COMPENSATING, saga.getStatus());
        assertEquals(SagaStep.COMPENSATE_T2, saga.getCurrentStep());
        assertEquals("broker down", saga.getLastError());
        verify(sagaRepo, times(2)).save(saga); // claimed, then the failure
    }

    @Test
    @SuppressWarnings("unchecked")
    void resumesSagaForwardWhenT2AndT3AlreadySucceeded() {
        SagaInstanceRepository sagaRepo = mock(SagaInstanceRepository.class);
        ScheduledFlightRepository flightRepo = mock(ScheduledFlightRepository.class);
        Fleet fleet = mock(Fleet.class);
        SlotReservationPort slots = mock(SlotReservationPort.class);
        ObjectProvider<SlotReservationPort> slotProvider = mock(ObjectProvider.class);
        when(slotProvider.getIfAvailable()).thenReturn(slots);

        SagaInstance saga = staleSaga();
        ScheduledFlight flight = new ScheduledFlight(
                42L, saga.getDepartureDateTime(), saga.getArrivalDateTime(),
                FlightStatus.PENDING, new IataCode("OPO"), new IataCode("LIS"),
                new RegistrationNumber("CS-TPA"), 1L);
        when(flightRepo.findById(42L)).thenReturn(Optional.of(flight));

        SagaRecoveryService service = new SagaRecoveryService(sagaRepo, flightRepo, fleet, slotProvider, 30);
        service.recover(saga);

        InOrder order = inOrder(fleet, flightRepo);
        order.verify(fleet).sendFlightToRoutes(argThat(c -> "SCHEDULED".equals(c.status()) && "42".equals(c.id())));
        order.verify(flightRepo).save(argThat(f -> f.getStatus() == FlightStatus.SCHEDULED));

        assertEquals(SagaStatus.COMPLETED, saga.getStatus());
        assertEquals(SagaStep.T4_SCHEDULED, saga.getCurrentStep());
    }

    @Test
    @SuppressWarnings("unchecked")
    void switchesToCompensationWhenResumeHitsRouteConflict() {
        SagaInstanceRepository sagaRepo = mock(SagaInstanceRepository.class);
        ScheduledFlightRepository flightRepo = mock(ScheduledFlightRepository.class);
        Fleet fleet = mock(Fleet.class);
        SlotReservationPort slots = mock(SlotReservationPort.class);
        ObjectProvider<SlotReservationPort> slotProvider = mock(ObjectProvider.class);
        when(slotProvider.getIfAvailable()).thenReturn(slots);

        SagaInstance saga = staleSaga();
        ScheduledFlight flight = new ScheduledFlight(
                42L, saga.getDepartureDateTime(), saga.getArrivalDateTime(),
                FlightStatus.PENDING, new IataCode("OPO"), new IataCode("LIS"),
                new RegistrationNumber("CS-TPA"), 1L);
        when(flightRepo.findById(42L)).thenReturn(Optional.of(flight));
        doThrow(new RouteConflictException("route inactive")).when(fleet).sendFlightToRoutes(org.mockito.ArgumentMatchers.any());

        SagaRecoveryService service = new SagaRecoveryService(sagaRepo, flightRepo, fleet, slotProvider, 30);
        service.recover(saga);

        verify(fleet).sendFlightToAircraft(argThat(c -> "CANCELED".equals(c.status())));
        verify(slots).releaseSlot("42");
        verify(flightRepo).save(argThat(f -> f.getStatus() == FlightStatus.CANCELED));
        assertEquals(SagaStatus.COMPENSATED, saga.getStatus());
    }

    @Test
    @SuppressWarnings("unchecked")
    void keepsCompensatingWhenFlightIsMissingOnRecoveringReplica() {
        SagaInstanceRepository sagaRepo = mock(SagaInstanceRepository.class);
        ScheduledFlightRepository flightRepo = mock(ScheduledFlightRepository.class);
        Fleet fleet = mock(Fleet.class);
        SlotReservationPort slots = mock(SlotReservationPort.class);
        ObjectProvider<SlotReservationPort> slotProvider = mock(ObjectProvider.class);
        when(slotProvider.getIfAvailable()).thenReturn(slots);

        SagaInstance saga = staleSaga();
        saga.setT3AircraftReserved(false);
        saga.setT2SlotReserved(false);
        when(flightRepo.findById(42L)).thenReturn(Optional.empty());

        SagaRecoveryService service = new SagaRecoveryService(sagaRepo, flightRepo, fleet, slotProvider, 30);
        service.compensate(saga);

        assertEquals(SagaStatus.COMPENSATING, saga.getStatus());
        assertEquals(SagaStep.COMPENSATE_T1, saga.getCurrentStep());
    }

    @Test
    @SuppressWarnings("unchecked")
    void completesSagaWhenFlightIsAlreadyScheduled() {
        SagaInstanceRepository sagaRepo = mock(SagaInstanceRepository.class);
        ScheduledFlightRepository flightRepo = mock(ScheduledFlightRepository.class);
        Fleet fleet = mock(Fleet.class);
        SlotReservationPort slots = mock(SlotReservationPort.class);
        ObjectProvider<SlotReservationPort> slotProvider = mock(ObjectProvider.class);
        when(slotProvider.getIfAvailable()).thenReturn(slots);

        SagaInstance saga = staleSaga();
        ScheduledFlight flight = new ScheduledFlight(
                42L, saga.getDepartureDateTime(), saga.getArrivalDateTime(),
                FlightStatus.SCHEDULED, new IataCode("OPO"), new IataCode("LIS"),
                new RegistrationNumber("CS-TPA"), 2L);
        when(flightRepo.findById(42L)).thenReturn(Optional.of(flight));

        SagaRecoveryService service = new SagaRecoveryService(sagaRepo, flightRepo, fleet, slotProvider, 30);
        service.recover(saga);

        assertEquals(SagaStatus.COMPLETED, saga.getStatus());
        assertEquals(SagaStep.T4_SCHEDULED, saga.getCurrentStep());
    }

    @Test
    @SuppressWarnings("unchecked")
    void skipsRecoveryWhenFlightIsMissingOnReplicaSoT2AndT3AreNotUndone() {
        SagaInstanceRepository sagaRepo = mock(SagaInstanceRepository.class);
        ScheduledFlightRepository flightRepo = mock(ScheduledFlightRepository.class);
        Fleet fleet = mock(Fleet.class);
        SlotReservationPort slots = mock(SlotReservationPort.class);
        ObjectProvider<SlotReservationPort> slotProvider = mock(ObjectProvider.class);
        when(slotProvider.getIfAvailable()).thenReturn(slots);

        SagaInstance saga = staleSaga();
        when(flightRepo.findById(42L)).thenReturn(Optional.empty());

        SagaRecoveryService service = new SagaRecoveryService(sagaRepo, flightRepo, fleet, slotProvider, 30);
        service.recover(saga);

        verify(fleet, org.mockito.Mockito.never()).sendFlightToAircraft(org.mockito.ArgumentMatchers.any());
        verify(slots, org.mockito.Mockito.never()).releaseSlot(org.mockito.ArgumentMatchers.any());
        verify(sagaRepo, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any());
        assertEquals(SagaStatus.IN_PROGRESS, saga.getStatus());
    }
}
