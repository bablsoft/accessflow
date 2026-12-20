package com.bablsoft.accessflow.realtime.internal.ws;

import com.bablsoft.accessflow.netzone.api.NetworkZoneClient;
import com.bablsoft.accessflow.netzone.api.NetworkZoneConnectionService;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSubject;
import com.bablsoft.accessflow.security.api.JwtClaims;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;

/**
 * Decides whether a pushed message about a datasource-scoped record may go to one session, by the
 * network the session was opened from (#1536). Fails closed for that session only: a session with
 * no claims, or a lookup that throws, is skipped without affecting the user's other sessions.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class SessionNetworkZone {

    private final NetworkZoneConnectionService networkZones;

    public boolean reaches(WebSocketSession session, NetworkZoneSubject subject) {
        var attributes = session.getAttributes();
        if (!(attributes.get(JwtHandshakeInterceptor.ATTR_CLAIMS) instanceof JwtClaims claims)) {
            return false;
        }
        var client = attributes.get(JwtHandshakeInterceptor.ATTR_NETWORK_CLIENT) instanceof NetworkZoneClient c
                ? c : null;
        try {
            return networkZones.reaches(client, claims, subject);
        } catch (RuntimeException ex) {
            log.warn("Network zone check for {} {} on session {} failed; not pushing: {}", subject.kind(),
                    subject.id(), session.getId(), ex.getMessage());
            return false;
        }
    }
}
