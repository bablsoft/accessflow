package com.bablsoft.accessflow.realtime.internal.ws;

import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.netzone.api.NetworkZoneClient;
import com.bablsoft.accessflow.netzone.api.NetworkZoneConnectionService;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSubject;
import com.bablsoft.accessflow.security.api.JwtClaims;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.WebSocketSession;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SessionNetworkZoneTest {

    private final NetworkZoneConnectionService networkZones = mock(NetworkZoneConnectionService.class);
    private final SessionNetworkZone sessionZone = new SessionNetworkZone(networkZones);
    private final NetworkZoneSubject subject = NetworkZoneSubject.query(UUID.randomUUID());
    private final JwtClaims claims = JwtClaims.forSystemRole(UUID.randomUUID(), "a@example.com",
            UserRoleType.REVIEWER, UUID.randomUUID());
    private final NetworkZoneClient client = new NetworkZoneClient("10.0.0.5", List.of());

    @Test
    void decidesForTheClientAndUserTheSessionWasOpenedWith() {
        var session = session(Map.of(JwtHandshakeInterceptor.ATTR_CLAIMS, claims,
                JwtHandshakeInterceptor.ATTR_NETWORK_CLIENT, client));
        when(networkZones.reaches(client, claims, subject)).thenReturn(true);

        assertThat(sessionZone.reaches(session, subject)).isTrue();

        when(networkZones.reaches(client, claims, subject)).thenReturn(false);
        assertThat(sessionZone.reaches(session, subject)).isFalse();
    }

    @Test
    void aSessionWithoutARecordedClientIsDecidedAsAnUnknownNetwork() {
        var session = session(Map.of(JwtHandshakeInterceptor.ATTR_CLAIMS, claims));
        when(networkZones.reaches(null, claims, subject)).thenReturn(false);

        assertThat(sessionZone.reaches(session, subject)).isFalse();
    }

    @Test
    void aSessionWithoutClaimsReachesNothing() {
        assertThat(sessionZone.reaches(session(Map.of()), subject)).isFalse();
        verifyNoInteractions(networkZones);
    }

    @Test
    void aFailingDecisionFailsClosed() {
        var session = session(Map.of(JwtHandshakeInterceptor.ATTR_CLAIMS, claims,
                JwtHandshakeInterceptor.ATTR_NETWORK_CLIENT, client));
        when(networkZones.reaches(any(), any(), any())).thenThrow(new IllegalStateException("db down"));

        assertThat(sessionZone.reaches(session, subject)).isFalse();
    }

    private static WebSocketSession session(Map<String, Object> attributes) {
        var session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn("s1");
        when(session.getAttributes()).thenReturn(new HashMap<>(attributes));
        return session;
    }
}
