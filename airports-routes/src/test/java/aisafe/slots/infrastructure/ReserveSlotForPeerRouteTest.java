package aisafe.slots.infrastructure;

import aisafe.routes.application.dtos.RouteForServicesResponse;
import aisafe.routes.domain.RouteStatus;
import aisafe.shared.application.PeerQueries;
import aisafe.slots.application.ReserveDepartureSlotUseCase;
import aisafe.slots.application.dtos.ReserveSlotRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** With the real transactions: the route is on another replica, and the reservation must still commit. */
@SpringBootTest
class ReserveSlotForPeerRouteTest {

    @MockitoBean private PeerQueries peers;
    @Autowired private ReserveDepartureSlotUseCase reserveSlot;

    @Test
    void ensureASlotIsReservedWhenAnotherReplicaHoldsTheRoute() {
        RouteForServicesResponse route = mock(RouteForServicesResponse.class);
        when(route.status()).thenReturn(RouteStatus.ACTIVE);
        when(peers.fetchFirst("/internal/routes/OPO/CDG", RouteForServicesResponse.class)).thenReturn(Optional.of(route));

        var result = reserveSlot.execute(new ReserveSlotRequest("peer-route-1", "OPO", "CDG", "Airbus A320neo",
                Instant.parse("2031-01-01T10:00:00Z")));

        assertEquals("RESERVED", result.outcome().toString());
    }
}
