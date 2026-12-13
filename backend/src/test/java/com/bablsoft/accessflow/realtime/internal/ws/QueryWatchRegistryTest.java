package com.bablsoft.accessflow.realtime.internal.ws;

import com.bablsoft.accessflow.realtime.internal.ws.QueryWatchRegistry.Watcher;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.WebSocketSession;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class QueryWatchRegistryTest {

    private final QueryWatchRegistry registry = new QueryWatchRegistry();
    private final UUID queryId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();

    @Test
    void watchRegistersTheSessionOncePerQuery() {
        var session = session("s1");

        assertThat(registry.watch(queryId, userId, session)).isTrue();
        assertThat(registry.watch(queryId, userId, session)).isTrue();

        assertThat(registry.watchers(queryId)).containsExactly(new Watcher(userId, session));
    }

    @Test
    void twoTabsOfOneUserAreSeparateWatchers() {
        var first = session("s1");
        var second = session("s2");

        registry.watch(queryId, userId, first);
        registry.watch(queryId, userId, second);

        assertThat(registry.watchers(queryId)).extracting(Watcher::session)
                .containsExactlyInAnyOrder(first, second);
    }

    @Test
    void unwatchRemovesOnlyThatQuery() {
        var session = session("s1");
        var other = UUID.randomUUID();
        registry.watch(queryId, userId, session);
        registry.watch(other, userId, session);

        registry.unwatch(queryId, session);

        assertThat(registry.watchers(queryId)).isEmpty();
        assertThat(registry.watchers(other)).hasSize(1);
    }

    @Test
    void unwatchOfSomethingNeverWatchedIsHarmless() {
        registry.unwatch(queryId, session("s1"));

        assertThat(registry.watchers(queryId)).isEmpty();
    }

    @Test
    void removeSessionDropsEveryWatchItHeldAndLeavesOtherSessions() {
        var closing = session("s1");
        var staying = session("s2");
        var other = UUID.randomUUID();
        registry.watch(queryId, userId, closing);
        registry.watch(other, userId, closing);
        registry.watch(queryId, userId, staying);

        registry.removeSession(closing);
        registry.removeSession(closing);

        assertThat(registry.watchers(other)).isEmpty();
        assertThat(registry.watchers(queryId)).extracting(Watcher::session).containsExactly(staying);
    }

    @Test
    void aSessionCannotWatchMoreThanTheCap() {
        var session = session("s1");
        for (int i = 0; i < QueryWatchRegistry.MAX_WATCHES_PER_SESSION; i++) {
            assertThat(registry.watch(UUID.randomUUID(), userId, session)).isTrue();
        }

        assertThat(registry.watch(queryId, userId, session)).isFalse();
        assertThat(registry.watchers(queryId)).isEmpty();

        // Freeing one slot admits the next watch.
        registry.removeSession(session);
        assertThat(registry.watch(queryId, userId, session)).isTrue();
    }

    @Test
    void aWatchOnASessionThatClosedMeanwhileIsNotKept() {
        var closed = mock(WebSocketSession.class);
        when(closed.getId()).thenReturn("gone");
        when(closed.isOpen()).thenReturn(false);

        assertThat(registry.watch(queryId, userId, closed)).isFalse();

        assertThat(registry.watchers(queryId)).isEmpty();
        // Nothing lingers for that session: a fresh, open session with the same id starts at zero.
        var reopened = session("gone");
        for (int i = 0; i < QueryWatchRegistry.MAX_WATCHES_PER_SESSION; i++) {
            assertThat(registry.watch(UUID.randomUUID(), userId, reopened)).isTrue();
        }
    }

    private static WebSocketSession session(String id) {
        var session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(id);
        when(session.isOpen()).thenReturn(true);
        return session;
    }
}
