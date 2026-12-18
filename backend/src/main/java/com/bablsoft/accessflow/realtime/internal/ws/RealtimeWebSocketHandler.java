package com.bablsoft.accessflow.realtime.internal.ws;

import com.bablsoft.accessflow.netzone.api.NetworkZoneClient;
import com.bablsoft.accessflow.netzone.api.NetworkZoneConnectionService;
import com.bablsoft.accessflow.security.api.JwtClaims;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
@RequiredArgsConstructor
@Slf4j
class RealtimeWebSocketHandler extends TextWebSocketHandler {

    private final SessionRegistry sessionRegistry;
    private final CollaborationCoordinator collaborationCoordinator;
    private final QueryWatchCoordinator queryWatchCoordinator;
    private final ObjectMapper objectMapper;
    private final NetworkZoneConnectionService networkZones;

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        var claims = (JwtClaims) session.getAttributes().get(JwtHandshakeInterceptor.ATTR_CLAIMS);
        if (claims == null) {
            // Should never happen — handshake interceptor returns false if it can't authenticate.
            log.warn("WS session {} opened without auth claims; closing", session.getId());
            try {
                session.close(CloseStatus.POLICY_VIOLATION);
            } catch (Exception ignored) {
                // best-effort
            }
            return;
        }
        sessionRegistry.register(claims.userId(), session);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        var claims = (JwtClaims) session.getAttributes().get(JwtHandshakeInterceptor.ATTR_CLAIMS);
        if (claims == null) {
            return;
        }
        // Inbound traffic is the collaboration protocol and the per-query watch frames; domain
        // events flow server -> client. Neither coordinator throws.
        JsonNode frame;
        try {
            frame = objectMapper.readTree(message.getPayload());
        } catch (RuntimeException ex) {
            log.warn("Dropping unparseable frame from session {}: {}", session.getId(),
                    ex.getMessage());
            return;
        }
        var typeNode = frame.get("type");
        var type = typeNode != null && typeNode.isString() ? typeNode.stringValue() : "";
        var client = (NetworkZoneClient) session.getAttributes().get(JwtHandshakeInterceptor.ATTR_NETWORK_CLIENT);
        networkZones.runAs(client, claims, () -> {
            if (QueryWatchCoordinator.handles(type)) {
                queryWatchCoordinator.handle(session, claims, type, frame);
            } else {
                collaborationCoordinator.handle(session, claims, frame);
            }
        });
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        var claims = (JwtClaims) session.getAttributes().get(JwtHandshakeInterceptor.ATTR_CLAIMS);
        if (claims != null) {
            sessionRegistry.unregister(claims.userId(), session);
        }
        collaborationCoordinator.onSessionClosed(session);
        queryWatchCoordinator.onSessionClosed(session);
    }
}
