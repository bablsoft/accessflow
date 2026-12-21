package com.bablsoft.accessflow.realtime.internal.ws;

import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.netzone.api.NetworkZoneClient;
import com.bablsoft.accessflow.netzone.api.NetworkZoneConnectionService;
import com.bablsoft.accessflow.security.api.JwtClaims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RealtimeWebSocketHandlerTest {

    @Mock SessionRegistry sessionRegistry;
    @Mock CollaborationCoordinator collaborationCoordinator;
    @Mock QueryWatchCoordinator queryWatchCoordinator;
    @Mock WebSocketSession session;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private RealtimeWebSocketHandler handler;
    private final List<NetworkZoneClient> zoneClients = new ArrayList<>();
    private final NetworkZoneConnectionService networkZones = new NetworkZoneConnectionService() {
        @Override
        public NetworkZoneClient currentClient() {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> T callAs(NetworkZoneClient client, JwtClaims claims, Supplier<T> action) {
            zoneClients.add(client);
            return action.get();
        }

        @Override
        public boolean reaches(NetworkZoneClient client, JwtClaims claims,
                               com.bablsoft.accessflow.netzone.api.NetworkZoneSubject subject) {
            throw new UnsupportedOperationException();
        }
    };

    @BeforeEach
    void setUp() {
        handler = new RealtimeWebSocketHandler(sessionRegistry, collaborationCoordinator,
                queryWatchCoordinator, objectMapper, networkZones);
    }

    @Test
    void afterConnectionEstablishedRegistersSessionWithUserIdFromClaims() throws Exception {
        var userId = UUID.randomUUID();
        var claims = JwtClaims.forSystemRole(userId, "u@example.com", UserRoleType.ANALYST, UUID.randomUUID());
        when(session.getAttributes()).thenReturn(attrs(claims));

        handler.afterConnectionEstablished(session);

        verify(sessionRegistry).register(userId, session);
    }

    @Test
    void afterConnectionEstablishedClosesSessionWhenClaimsMissing() throws Exception {
        when(session.getAttributes()).thenReturn(new HashMap<>());

        handler.afterConnectionEstablished(session);

        verify(session).close(CloseStatus.POLICY_VIOLATION);
        verifyNoInteractions(sessionRegistry);
    }

    @Test
    void handleTextMessageRoutesToCollaborationCoordinator() {
        var claims = JwtClaims.forSystemRole(UUID.randomUUID(), "u@example.com", UserRoleType.REVIEWER, UUID.randomUUID());
        when(session.getAttributes()).thenReturn(attrs(claims));
        var payload = "{\"type\":\"collab.join\",\"query_id\":\"" + UUID.randomUUID() + "\"}";

        handler.handleTextMessage(session, new TextMessage(payload));

        verify(collaborationCoordinator).handle(session, claims, objectMapper.readTree(payload));
        verifyNoInteractions(queryWatchCoordinator);
    }

    @Test
    void framesRunAsTheClientNetworkOfTheUpgradeRequest() {
        var claims = JwtClaims.forSystemRole(UUID.randomUUID(), "u@example.com", UserRoleType.REVIEWER, UUID.randomUUID());
        var client = new NetworkZoneClient("10.0.0.5", List.of("172.20.0.7"));
        var attributes = attrs(claims);
        attributes.put(JwtHandshakeInterceptor.ATTR_NETWORK_CLIENT, client);
        when(session.getAttributes()).thenReturn(attributes);

        handler.handleTextMessage(session, new TextMessage("{\"type\":\"collab.join\"}"));

        assertThat(zoneClients).containsExactly(client);
    }

    @Test
    void handleTextMessageRoutesWatchFramesToTheWatchCoordinator() {
        var claims = JwtClaims.forSystemRole(UUID.randomUUID(), "u@example.com", UserRoleType.REVIEWER, UUID.randomUUID());
        when(session.getAttributes()).thenReturn(attrs(claims));
        for (var type : new String[] {"query.watch", "query.unwatch"}) {
            var payload = "{\"type\":\"" + type + "\",\"query_id\":\"" + UUID.randomUUID() + "\"}";

            handler.handleTextMessage(session, new TextMessage(payload));

            verify(queryWatchCoordinator).handle(session, claims, type,
                    objectMapper.readTree(payload));
        }
        verifyNoInteractions(collaborationCoordinator);
    }

    @Test
    void handleTextMessageDropsUnparseableAndUntypedFrames() {
        var claims = JwtClaims.forSystemRole(UUID.randomUUID(), "u@example.com", UserRoleType.REVIEWER, UUID.randomUUID());
        when(session.getAttributes()).thenReturn(attrs(claims));

        handler.handleTextMessage(session, new TextMessage("{not json"));
        verifyNoInteractions(collaborationCoordinator, queryWatchCoordinator);

        // No type: left to the collaboration coordinator, which ignores unknown frames.
        handler.handleTextMessage(session, new TextMessage("{\"type\":7}"));
        verify(collaborationCoordinator).handle(session, claims, objectMapper.readTree("{\"type\":7}"));
        verifyNoInteractions(queryWatchCoordinator);
    }

    @Test
    void handleTextMessageIgnoredWhenClaimsMissing() {
        when(session.getAttributes()).thenReturn(new HashMap<>());

        handler.handleTextMessage(session, new TextMessage("{\"type\":\"collab.join\"}"));

        verifyNoInteractions(collaborationCoordinator, queryWatchCoordinator);
    }

    @Test
    void afterConnectionClosedUnregistersAndEvictsFromRooms() {
        var userId = UUID.randomUUID();
        var claims = JwtClaims.forSystemRole(userId, "u@example.com", UserRoleType.ANALYST, UUID.randomUUID());
        when(session.getAttributes()).thenReturn(attrs(claims));

        handler.afterConnectionClosed(session, CloseStatus.NORMAL);

        verify(sessionRegistry).unregister(userId, session);
        verify(collaborationCoordinator).onSessionClosed(session);
        verify(queryWatchCoordinator).onSessionClosed(session);
    }

    @Test
    void afterConnectionClosedStillEvictsRoomsWhenClaimsMissing() {
        when(session.getAttributes()).thenReturn(new HashMap<>());

        handler.afterConnectionClosed(session, CloseStatus.NORMAL);

        verifyNoInteractions(sessionRegistry);
        verify(collaborationCoordinator).onSessionClosed(session);
        verify(queryWatchCoordinator).onSessionClosed(session);
    }

    private static Map<String, Object> attrs(JwtClaims claims) {
        var map = new HashMap<String, Object>();
        map.put(JwtHandshakeInterceptor.ATTR_CLAIMS, claims);
        return map;
    }
}
