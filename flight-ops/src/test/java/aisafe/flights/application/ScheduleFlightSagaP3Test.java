package aisafe.flights.application;

import aisafe.fleet.application.Fleet;
import aisafe.fleet.domain.AircraftConflictException;
import aisafe.fleet.domain.AircraftInfo;
import aisafe.fleet.domain.FleetUnavailableException;
import aisafe.fleet.domain.RouteConflictException;
import aisafe.fleet.domain.RouteInfo;
import aisafe.flights.application.SlotReservationPort.SlotReservationResult;
import aisafe.flights.application.dtos.FlightResponse;
import aisafe.flights.application.dtos.ScheduleFlightRequest;
import aisafe.flights.domain.AircraftUnavailableException;
import aisafe.flights.domain.FlightStatus;
import aisafe.flights.domain.SagaStep;
import aisafe.flights.domain.ScheduledFlight;
import aisafe.flights.domain.ScheduledFlightRepository;
import aisafe.shared.application.Versioned;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ScheduleFlightSagaP3Test {

    private static final OffsetDateTime DEP = OffsetDateTime.of(2026, 12, 22, 10, 15, 0, 0, ZoneOffset.UTC);
    private static final OffsetDateTime ARR = OffsetDateTime.of(2026, 12, 22, 12, 15, 0, 0, ZoneOffset.UTC);

    private static RouteInfo activeRoute() {
        return new RouteInfo("OPO", "LIS", "ACTIVE", 45, 100, 200.0, 300.0);
    }

    private static AircraftInfo availableAircraft() {
        return new AircraftInfo("CS-TPA", "A320", "AVAILABLE", 180, 2500.0, 3.0);
    }

    private static ScheduleFlightRequest sampleRequest() {
        return new ScheduleFlightRequest("CS-TPA", "OPO", "LIS", DEP, ARR);
    }

    private static ScheduledFlight savedCopy(ScheduledFlight f, long id) {
        return new ScheduledFlight(id, f.getDepartureDateTime(), f.getArrivalDateTime(),
                f.getStatus(), f.getOriginCode(), f.getDestinationCode(), f.getAircraftRegistrationNumber(), 1L);
    }

    @Test
    void fullSagaPersistsStateAndExecutesT1T2T3T4InOrder() {
        ScheduledFlightRepository repo = mock(ScheduledFlightRepository.class);
        FlightsAcrossReplicas across = mock(FlightsAcrossReplicas.class);
        Fleet fleet = mock(Fleet.class);
        SagaCompensationPort comp = mock(SagaCompensationPort.class);
        SagaStatePort state = mock(SagaStatePort.class);
        SlotReservationPort slots = mock(SlotReservationPort.class);

        when(fleet.findRoute("OPO", "LIS")).thenReturn(Optional.of(activeRoute()));
        when(fleet.findAircraft("CS-TPA")).thenReturn(Optional.of(availableAircraft()));
        when(across.findAll()).thenReturn(List.of());
        when(state.hasOverlappingInProgressSaga("CS-TPA", DEP, ARR)).thenReturn(false);
        when(repo.save(any(ScheduledFlight.class))).thenAnswer(inv -> savedCopy(inv.getArgument(0), 42L));
        SlotReservationResult reserved = new SlotReservationResult(
                "RESERVED", "42", "OPO", Instant.parse("2026-12-22T10:00:00Z"), 1, null, "Slot 1");
        when(slots.reserveSlot("42", "OPO", "LIS", "A320", DEP.toInstant())).thenReturn(reserved);

        ScheduleFlightUseCase useCase = new ScheduleFlightUseCase(repo, across, fleet, comp, state, slots);
        FlightResponse response = useCase.execute(sampleRequest());

        assertEquals(FlightStatus.SCHEDULED, response.status());
        InOrder order = inOrder(state, slots, fleet);
        order.verify(state).startSaga(anyString(), eq("42"), eq("CS-TPA"), eq("A320"), eq("OPO"), eq("LIS"), eq(DEP), eq(ARR));
        order.verify(slots).reserveSlot("42", "OPO", "LIS", "A320", DEP.toInstant());
        order.verify(state).markSlotReserved(anyString(), eq(reserved));
        order.verify(fleet).sendFlightToAircraft(any());
        order.verify(state).markAircraftReserved(anyString());
        order.verify(fleet).sendFlightToRoutes(any());
        order.verify(state).markCompleted(anyString());
    }

    @Test
    void t2SlotRejectionCompensatesT1AndSkipsT3() {
        ScheduledFlightRepository repo = mock(ScheduledFlightRepository.class);
        FlightsAcrossReplicas across = mock(FlightsAcrossReplicas.class);
        Fleet fleet = mock(Fleet.class);
        SagaCompensationPort comp = mock(SagaCompensationPort.class);
        SagaStatePort state = mock(SagaStatePort.class);
        SlotReservationPort slots = mock(SlotReservationPort.class);

        when(fleet.findRoute("OPO", "LIS")).thenReturn(Optional.of(activeRoute()));
        when(fleet.findAircraft("CS-TPA")).thenReturn(Optional.of(availableAircraft()));
        when(across.findAll()).thenReturn(List.of());
        when(repo.save(any(ScheduledFlight.class))).thenAnswer(inv -> savedCopy(inv.getArgument(0), 42L));
        when(slots.reserveSlot("42", "OPO", "LIS", "A320", DEP.toInstant()))
                .thenReturn(new SlotReservationResult("REJECTED", "42", null, null, null, "NO_SLOT_AVAILABLE", "All slots taken"));

        ScheduleFlightUseCase useCase = new ScheduleFlightUseCase(repo, across, fleet, comp, state, slots);

        assertThrows(RouteConflictException.class, () -> useCase.execute(sampleRequest()));
        verify(fleet, never()).sendFlightToAircraft(any());
        verify(slots, never()).releaseSlot(anyString());
        verify(state).markCompensating(anyString(), eq(SagaStep.COMPENSATE_T1), eq("All slots taken"));
        verify(state).markCompensated(anyString(), eq("All slots taken"));
    }

    @Test
    void t3ConflictReleasesT2SlotAndCompensatesT1() {
        ScheduledFlightRepository repo = mock(ScheduledFlightRepository.class);
        FlightsAcrossReplicas across = mock(FlightsAcrossReplicas.class);
        Fleet fleet = mock(Fleet.class);
        SagaCompensationPort comp = mock(SagaCompensationPort.class);
        SagaStatePort state = mock(SagaStatePort.class);
        SlotReservationPort slots = mock(SlotReservationPort.class);

        when(fleet.findRoute("OPO", "LIS")).thenReturn(Optional.of(activeRoute()));
        when(fleet.findAircraft("CS-TPA")).thenReturn(Optional.of(availableAircraft()));
        when(across.findAll()).thenReturn(List.of());
        when(repo.save(any(ScheduledFlight.class))).thenAnswer(inv -> savedCopy(inv.getArgument(0), 42L));
        when(slots.reserveSlot("42", "OPO", "LIS", "A320", DEP.toInstant()))
                .thenReturn(new SlotReservationResult("RESERVED", "42", "OPO", Instant.parse("2026-12-22T10:00:00Z"), 1, null, "Slot 1"));
        doThrow(new AircraftConflictException("Turnaround violation")).when(fleet).sendFlightToAircraft(any());

        ScheduleFlightUseCase useCase = new ScheduleFlightUseCase(repo, across, fleet, comp, state, slots);

        assertThrows(AircraftUnavailableException.class, () -> useCase.execute(sampleRequest()));
        verify(slots).releaseSlot("42");
        verify(fleet, never()).sendFlightToRoutes(any());
        verify(state).markCompensating(anyString(), eq(SagaStep.COMPENSATE_T2), anyString());
        verify(state).markCompensated(anyString(), anyString());
    }

    @Test
    void c5ConflictCompensatesT3ThenT2ThenT1() {
        ScheduledFlightRepository repo = mock(ScheduledFlightRepository.class);
        FlightsAcrossReplicas across = mock(FlightsAcrossReplicas.class);
        Fleet fleet = mock(Fleet.class);
        SagaCompensationPort comp = mock(SagaCompensationPort.class);
        SagaStatePort state = mock(SagaStatePort.class);
        SlotReservationPort slots = mock(SlotReservationPort.class);

        when(fleet.findRoute("OPO", "LIS")).thenReturn(Optional.of(activeRoute()));
        when(fleet.findAircraft("CS-TPA")).thenReturn(Optional.of(availableAircraft()));
        when(across.findAll()).thenReturn(List.of());
        when(repo.save(any(ScheduledFlight.class))).thenAnswer(inv -> savedCopy(inv.getArgument(0), 42L));
        when(slots.reserveSlot("42", "OPO", "LIS", "A320", DEP.toInstant()))
                .thenReturn(new SlotReservationResult("RESERVED", "42", "OPO", Instant.parse("2026-12-22T10:00:00Z"), 1, null, "Slot 1"));
        doNothing().when(fleet).sendFlightToAircraft(any());
        doThrow(new RouteConflictException("Route deactivated")).when(fleet).sendFlightToRoutes(any());

        ScheduleFlightUseCase useCase = new ScheduleFlightUseCase(repo, across, fleet, comp, state, slots);

        assertThrows(RouteConflictException.class, () -> useCase.execute(sampleRequest()));
        InOrder order = inOrder(fleet, slots, state);
        order.verify(fleet).sendFlightToAircraft(argThat(c -> "CANCELED".equals(c.status())));
        order.verify(slots).releaseSlot("42");
        order.verify(state).markCompensated(anyString(), anyString());
    }

    @Test
    void overlappingInProgressSagaBlocksConcurrentRequest() {
        ScheduledFlightRepository repo = mock(ScheduledFlightRepository.class);
        FlightsAcrossReplicas across = mock(FlightsAcrossReplicas.class);
        Fleet fleet = mock(Fleet.class);
        SagaCompensationPort comp = mock(SagaCompensationPort.class);
        SagaStatePort state = mock(SagaStatePort.class);
        SlotReservationPort slots = mock(SlotReservationPort.class);

        when(fleet.findRoute("OPO", "LIS")).thenReturn(Optional.of(activeRoute()));
        when(fleet.findAircraft("CS-TPA")).thenReturn(Optional.of(availableAircraft()));
        when(across.findAll()).thenReturn(List.of());
        when(state.hasOverlappingInProgressSaga("CS-TPA", DEP, ARR)).thenReturn(true);

        ScheduleFlightUseCase useCase = new ScheduleFlightUseCase(repo, across, fleet, comp, state, slots);

        assertThrows(AircraftUnavailableException.class, () -> useCase.execute(sampleRequest()));
        verify(repo, never()).save(any());
    }

    @Test
    void twoConcurrentOverlappingSagasNeverBothSucceed() throws Exception {
        List<ScheduledFlight> store = new CopyOnWriteArrayList<>();
        AtomicLong ids = new AtomicLong(1);
        ScheduledFlightRepository repo = mock(ScheduledFlightRepository.class);
        FlightsAcrossReplicas across = mock(FlightsAcrossReplicas.class);
        Fleet fleet = mock(Fleet.class);
        SagaCompensationPort comp = mock(SagaCompensationPort.class);

        when(fleet.findRoute("OPO", "LIS")).thenReturn(Optional.of(activeRoute()));
        when(fleet.findAircraft("CS-TPA")).thenReturn(Optional.of(availableAircraft()));
        when(across.findAll()).thenAnswer(inv -> store.stream().map(f -> new Versioned<>(f, 1L)).toList());
        when(across.hasOverlappingFlight(anyString(), any(), any())).thenCallRealMethod();
        when(repo.save(any(ScheduledFlight.class))).thenAnswer(inv -> {
            ScheduledFlight f = inv.getArgument(0);
            ScheduledFlight persisted = savedCopy(f, f.getId() != null ? f.getId() : ids.getAndIncrement());
            store.removeIf(existing -> existing.getId().equals(persisted.getId()));
            store.add(persisted);
            return persisted;
        });

        ScheduleFlightUseCase useCase = new ScheduleFlightUseCase(repo, across, fleet, comp);
        ScheduleFlightRequest req1 = new ScheduleFlightRequest("CS-TPA", "OPO", "LIS", DEP, ARR);
        ScheduleFlightRequest req2 = new ScheduleFlightRequest("CS-TPA", "OPO", "LIS", DEP.plusMinutes(30), ARR.plusMinutes(30));

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> f1 = pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    useCase.execute(req1);
                    successes.incrementAndGet();
                } catch (AircraftUnavailableException e) {
                    conflicts.incrementAndGet();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            Future<?> f2 = pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    useCase.execute(req2);
                    successes.incrementAndGet();
                } catch (AircraftUnavailableException e) {
                    conflicts.incrementAndGet();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            ready.await();
            start.countDown();
            f1.get();
            f2.get();
        }

        assertEquals(1, successes.get(), "Exactly one concurrent overlapping Saga must succeed");
        assertEquals(1, conflicts.get(), "The second concurrent overlapping Saga must fail");
    }

    @Test
    void lostT2ReplyCompensatesT2IdempotentlyAndCancelsT1() {
        ScheduledFlightRepository repo = mock(ScheduledFlightRepository.class);
        FlightsAcrossReplicas across = mock(FlightsAcrossReplicas.class);
        Fleet fleet = mock(Fleet.class);
        SagaCompensationPort comp = mock(SagaCompensationPort.class);
        SagaStatePort state = mock(SagaStatePort.class);
        SlotReservationPort slots = mock(SlotReservationPort.class);

        when(fleet.findRoute("OPO", "LIS")).thenReturn(Optional.of(activeRoute()));
        when(fleet.findAircraft("CS-TPA")).thenReturn(Optional.of(availableAircraft()));
        when(across.findAll()).thenReturn(List.of());
        when(repo.save(any(ScheduledFlight.class))).thenAnswer(inv -> savedCopy(inv.getArgument(0), 42L));
        when(slots.reserveSlot("42", "OPO", "LIS", "A320", DEP.toInstant()))
                .thenThrow(new FleetUnavailableException("reply lost"));

        ScheduleFlightUseCase useCase = new ScheduleFlightUseCase(repo, across, fleet, comp, state, slots);

        assertThrows(FleetUnavailableException.class, () -> useCase.execute(sampleRequest()));
        InOrder order = inOrder(state, slots);
        order.verify(state).markSlotPending(anyString());
        order.verify(slots).reserveSlot("42", "OPO", "LIS", "A320", DEP.toInstant());
        order.verify(state).markCompensating(anyString(), eq(SagaStep.COMPENSATE_T2), eq("reply lost"));
        order.verify(slots).releaseSlot("42");
        order.verify(state).markCompensated(anyString(), eq("reply lost"));
        verify(fleet, never()).sendFlightToAircraft(any());
    }

    @Test
    void lostT3ReplyCompensatesT3ThenT2ThenT1() {
        ScheduledFlightRepository repo = mock(ScheduledFlightRepository.class);
        FlightsAcrossReplicas across = mock(FlightsAcrossReplicas.class);
        Fleet fleet = mock(Fleet.class);
        SagaCompensationPort comp = mock(SagaCompensationPort.class);
        SagaStatePort state = mock(SagaStatePort.class);
        SlotReservationPort slots = mock(SlotReservationPort.class);

        when(fleet.findRoute("OPO", "LIS")).thenReturn(Optional.of(activeRoute()));
        when(fleet.findAircraft("CS-TPA")).thenReturn(Optional.of(availableAircraft()));
        when(across.findAll()).thenReturn(List.of());
        when(repo.save(any(ScheduledFlight.class))).thenAnswer(inv -> savedCopy(inv.getArgument(0), 42L));
        when(slots.reserveSlot("42", "OPO", "LIS", "A320", DEP.toInstant()))
                .thenReturn(new SlotReservationResult("RESERVED", "42", "OPO", Instant.parse("2026-12-22T10:00:00Z"), 1, null, "Slot 1"));
        doThrow(new FleetUnavailableException("T3 reply lost"))
                .when(fleet).sendFlightToAircraft(argThat(c -> "SCHEDULED".equals(c.status())));

        ScheduleFlightUseCase useCase = new ScheduleFlightUseCase(repo, across, fleet, comp, state, slots);

        assertThrows(FleetUnavailableException.class, () -> useCase.execute(sampleRequest()));
        InOrder order = inOrder(state, fleet, slots);
        order.verify(state).markAircraftPending(anyString());
        order.verify(fleet).sendFlightToAircraft(argThat(c -> "SCHEDULED".equals(c.status())));
        order.verify(state).markCompensating(anyString(), eq(SagaStep.COMPENSATE_T3), eq("T3 reply lost"));
        order.verify(fleet).sendFlightToAircraft(argThat(c -> "CANCELED".equals(c.status())));
        order.verify(slots).releaseSlot("42");
        order.verify(state).markCompensated(anyString(), eq("T3 reply lost"));
    }

    @Test
    void failedT2CompensationLeavesSagaCompensatingForRecoveryRetry() {
        ScheduledFlightRepository repo = mock(ScheduledFlightRepository.class);
        FlightsAcrossReplicas across = mock(FlightsAcrossReplicas.class);
        Fleet fleet = mock(Fleet.class);
        SagaCompensationPort comp = mock(SagaCompensationPort.class);
        SagaStatePort state = mock(SagaStatePort.class);
        SlotReservationPort slots = mock(SlotReservationPort.class);

        when(fleet.findRoute("OPO", "LIS")).thenReturn(Optional.of(activeRoute()));
        when(fleet.findAircraft("CS-TPA")).thenReturn(Optional.of(availableAircraft()));
        when(across.findAll()).thenReturn(List.of());
        when(repo.save(any(ScheduledFlight.class))).thenAnswer(inv -> savedCopy(inv.getArgument(0), 42L));
        when(slots.reserveSlot("42", "OPO", "LIS", "A320", DEP.toInstant()))
                .thenReturn(new SlotReservationResult("RESERVED", "42", "OPO", Instant.parse("2026-12-22T10:00:00Z"), 1, null, "Slot 1"));
        doThrow(new FleetUnavailableException("airports-routes down")).when(slots).releaseSlot("42");
        doThrow(new aisafe.fleet.domain.AircraftConflictException("R1 limit"))
                .when(fleet).sendFlightToAircraft(argThat(c -> "SCHEDULED".equals(c.status())));

        ScheduleFlightUseCase useCase = new ScheduleFlightUseCase(repo, across, fleet, comp, state, slots);

        assertThrows(AircraftUnavailableException.class, () -> useCase.execute(sampleRequest()));
        verify(state, never()).markSlotReleased(anyString());
        verify(state, never()).markCompensated(anyString(), anyString());
        verify(state, org.mockito.Mockito.atLeastOnce()).markCompensating(anyString(), eq(SagaStep.COMPENSATE_T2), anyString());
    }
}
