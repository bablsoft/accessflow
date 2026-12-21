package com.bablsoft.accessflow.realtime.internal.ws;

import com.bablsoft.accessflow.netzone.api.NetworkZoneSubject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SessionRegistryTest {

    private final SessionNetworkZone networkZone = mock(SessionNetworkZone.class);
    private final NetworkZoneSubject subject = NetworkZoneSubject.query(UUID.randomUUID());
    private SessionRegistry registry;
    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        registry = new SessionRegistry(networkZone);
        when(networkZone.reaches(any(), any())).thenReturn(true);
    }

    @Test
    void registerAndUnregisterTracksSessionCount() {
        var session = openSession();

        registry.register(userId, session);
        assertThat(registry.sessionCount(userId)).isEqualTo(1);

        registry.unregister(userId, session);
        assertThat(registry.sessionCount(userId)).isZero();
    }

    @Test
    void sendToUserDeliversToEveryActiveSession() throws Exception {
        var s1 = openSession();
        var s2 = openSession();
        registry.register(userId, s1);
        registry.register(userId, s2);

        registry.sendToUser(userId, "{}");

        verify(s1).sendMessage(any(TextMessage.class));
        verify(s2).sendMessage(any(TextMessage.class));
    }

    @Test
    void sendToSessionDeliversToThatSessionOnly() throws Exception {
        var target = openSession();
        var sibling = openSession();
        registry.register(userId, target);
        registry.register(userId, sibling);

        registry.sendToSession(userId, target, "{}", subject);

        verify(target).sendMessage(any(TextMessage.class));
        verify(sibling, never()).sendMessage(any(TextMessage.class));
    }

    @Test
    void sendToSessionDropsAClosedSession() throws Exception {
        var closed = mock(WebSocketSession.class);
        when(closed.isOpen()).thenReturn(false);
        registry.register(userId, closed);

        registry.sendToSession(userId, closed, "{}", subject);

        verify(closed, never()).sendMessage(any(TextMessage.class));
        assertThat(registry.sessionCount(userId)).isZero();
    }

    @Test
    void scopedSendToUserSkipsOnlyTheSessionsOutsideTheZone() throws Exception {
        var inZone = openSession();
        var outOfZone = openSession();
        registry.register(userId, inZone);
        registry.register(userId, outOfZone);
        when(networkZone.reaches(outOfZone, subject)).thenReturn(false);

        registry.sendToUser(userId, "{}", subject);

        verify(inZone).sendMessage(any(TextMessage.class));
        verify(outOfZone, never()).sendMessage(any());
        assertThat(registry.sessionCount(userId)).isEqualTo(2);
    }

    @Test
    void scopedSendToUserIsNoOpWithoutSessions() {
        registry.sendToUser(UUID.randomUUID(), "{}", subject);
        verify(networkZone, never()).reaches(any(), any());
    }

    @Test
    void scopedSendToSessionSkipsASessionOutsideTheZone() throws Exception {
        var session = openSession();
        registry.register(userId, session);
        when(networkZone.reaches(session, subject)).thenReturn(false);

        registry.sendToSession(userId, session, "{}", subject);

        verify(session, never()).sendMessage(any());
    }

    @Test
    void sendToUserSilentlyDropsClosedSessions() throws Exception {
        var open = openSession();
        var closed = mock(WebSocketSession.class);
        when(closed.isOpen()).thenReturn(false);
        registry.register(userId, open);
        registry.register(userId, closed);

        registry.sendToUser(userId, "{}");

        verify(open).sendMessage(any(TextMessage.class));
        verify(closed, never()).sendMessage(any());
        assertThat(registry.sessionCount(userId)).isEqualTo(1);
    }

    @Test
    void sendToUserDropsSessionWhenSendThrows() throws Exception {
        var session = openSession();
        doThrow(new IOException("network down")).when(session).sendMessage(any());
        registry.register(userId, session);

        registry.sendToUser(userId, "{}");

        assertThat(registry.sessionCount(userId)).isZero();
    }

    @Test
    void sendToUserIsNoOpWhenUserHasNoSessions() {
        // Should not throw even when no sessions registered for that user.
        registry.sendToUser(UUID.randomUUID(), "{}");
        assertThat(registry.sessionCount(userId)).isZero();
    }

    private WebSocketSession openSession() {
        var session = mock(WebSocketSession.class);
        when(session.isOpen()).thenReturn(true);
        return session;
    }
}
