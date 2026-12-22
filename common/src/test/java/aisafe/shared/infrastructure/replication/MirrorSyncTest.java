package aisafe.shared.infrastructure.replication;

import aisafe.shared.infrastructure.peers.PeerClient;
import aisafe.shared.infrastructure.security.ServiceTokens;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** Green (fo-green-3..5) and its mirror Blue (fo-0..2). */
class MirrorSyncTest {

    private static final String SECRET = "dW5pdC10ZXN0cy1vbmx5LW5vdC1hLXJlYWwtc2VjcmV0LTAxMjM0NTY3ODk=";
    private static final List<String> BLUE = List.of("http://fo-0.fo:1", "http://fo-1.fo:1", "http://fo-2.fo:1");
    private static final List<String> GREEN = List.of("http://fo-green-3.fo:1", "http://fo-green-4.fo:1", "http://fo-green-5.fo:1");

    record Thing(String name) {}

    private final PeerClient peerClient = mock(PeerClient.class);
    private final ReplicaApplier applier = mock(ReplicaApplier.class);
    @SuppressWarnings("unchecked")
    private final ReplicaHandler<Thing> things = mock(ReplicaHandler.class);

    @BeforeEach
    void setUp() {
        when(things.type()).thenReturn("things");
        when(peerClient.send(any(), eq(HttpMethod.GET), any(), any(), any())).thenReturn(answer("[]"));
    }

    private MirrorSync replica(String self, List<String> ring, List<String> mirror, boolean mirrorExists) {
        return new MirrorSync(List.of(things), new ReplicaRing(self, ring), mirror, peerClient,
                new ServiceTokens(SECRET, self), applier, JsonMapper.builder().build(), url -> mirrorExists);
    }

    private static PeerClient.PeerResponse answer(String json) {
        return new PeerClient.PeerResponse("peer", HttpStatus.OK, HttpHeaders.EMPTY, json.getBytes(StandardCharsets.UTF_8), false);
    }

    private static String change(String key, String home) {
        return "{\"key\":\"" + key + "\",\"home\":\"" + home + "\",\"payload\":{\"name\":\"n\"},\"stamp\":10,\"stampNode\":\"" + home + "\",\"deleted\":false}";
    }

    @Test
    void ensureGreenTakesFromBlueWhatItsPositionHolds() {
        when(peerClient.send(eq(BLUE.get(0)), eq(HttpMethod.GET), eq("/internal/replicas/things"), any(), any()))
                .thenReturn(answer("[" + change("a", "fo-0") + "," + change("b", "fo-1") + "," + change("c", "fo-2") + "]"));

        replica("fo-green-3", GREEN, BLUE, true).run(null);

        // The first of Green holds what is home at itself (a) and at the one before it (c)
        verify(applier).apply(eq(things), argThat(e -> e.key().equals("a") && e.home().equals("fo-green-3") && e.stampNode().equals("fo-0")));
        verify(applier).apply(eq(things), argThat(e -> e.key().equals("c") && e.home().equals("fo-green-5")));
        verifyNoMoreInteractions(applier);
    }

    @Test
    void ensureBlueTakesBackWhatWasWrittenToGreen() {
        when(peerClient.send(eq(GREEN.get(1)), eq(HttpMethod.GET), eq("/internal/replicas/things"), any(), any()))
                .thenReturn(answer("[" + change("new", "fo-green-4") + "]"));

        replica("fo-1", BLUE, GREEN, true).run(null);

        verify(applier).apply(eq(things), argThat(e -> e.key().equals("new") && e.home().equals("fo-1")));
    }

    @Test
    void ensureNothingIsAskedWithoutAMirror() {
        replica("fo-0", BLUE, GREEN, false).run(null);
        replica("fo-0", BLUE, List.of(), true).run(null);

        verifyNoInteractions(peerClient, applier);
    }

    @Test
    void ensureAChangeThatFailsDoesNotStopTheOthers() {
        when(peerClient.send(eq(BLUE.get(0)), eq(HttpMethod.GET), any(), any(), any()))
                .thenReturn(answer("[" + change("bad", "fo-0") + "," + change("good", "fo-0") + "]"));
        when(applier.apply(eq(things), argThat(e -> e != null && e.key().equals("bad")))).thenThrow(new IllegalStateException("no"));

        replica("fo-green-3", GREEN, BLUE, true).run(null);

        verify(applier).apply(eq(things), argThat(e -> e != null && e.key().equals("good")));
    }
}
