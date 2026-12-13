package com.bablsoft.accessflow.realtime.internal.ws;

import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.security.api.JwtClaims;
import com.bablsoft.accessflow.workflow.api.QueryReadAccessService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class QueryWatchCoordinatorTest {

    @Mock QueryReadAccessService queryReadAccessService;
    @Mock QueryWatchRegistry mockRegistry;
    @Mock WebSocketSession session;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final QueryWatchRegistry registry = new QueryWatchRegistry();
    private final UUID queryId = UUID.randomUUID();
    private final JwtClaims claims = JwtClaims.forSystemRole(UUID.randomUUID(), "u@example.com",
            UserRoleType.REVIEWER, UUID.randomUUID());

    private QueryWatchCoordinator coordinator;

    @BeforeEach
    void setUp() {
        coordinator = new QueryWatchCoordinator(registry, queryReadAccessService);
        lenient().when(session.getId()).thenReturn("s1");
        lenient().when(session.isOpen()).thenReturn(true);
    }

    @Test
    void handlesOnlyItsOwnFrameTypes() {
        assertThat(QueryWatchCoordinator.handles("query.watch")).isTrue();
        assertThat(QueryWatchCoordinator.handles("query.unwatch")).isTrue();
        assertThat(QueryWatchCoordinator.handles("collab.join")).isFalse();
        assertThat(QueryWatchCoordinator.handles("")).isFalse();
    }

    @Test
    void watchIsRegisteredWhenTheQueryIsReadable() {
        when(queryReadAccessService.canRead(queryId, claims.userId(), claims.organizationId(),
                claims.permissions())).thenReturn(true);

        coordinator.handle(session, claims, "query.watch", frame("query.watch", queryId.toString()));

        assertThat(registry.watchers(queryId)).singleElement()
                .satisfies(watcher -> assertThat(watcher.userId()).isEqualTo(claims.userId()));
    }

    @Test
    void watchOnAnUnreadableQueryIsDroppedWithoutAReply() throws Exception {
        when(queryReadAccessService.canRead(queryId, claims.userId(), claims.organizationId(),
                claims.permissions())).thenReturn(false);

        coordinator.handle(session, claims, "query.watch", frame("query.watch", queryId.toString()));

        assertThat(registry.watchers(queryId)).isEmpty();
        verify(session, org.mockito.Mockito.never())
                .sendMessage(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void unwatchRemovesTheWatchWithoutAnAccessCheck() {
        registry.watch(queryId, claims.userId(), session);

        coordinator.handle(session, claims, "query.unwatch",
                frame("query.unwatch", queryId.toString()));

        assertThat(registry.watchers(queryId)).isEmpty();
        verifyNoInteractions(queryReadAccessService);
    }

    @Test
    void framesWithoutAUsableQueryIdAreIgnored() {
        coordinator.handle(session, claims, "query.watch", frame("query.watch", "not-a-uuid"));
        coordinator.handle(session, claims, "query.watch",
                objectMapper.createObjectNode().put("type", "query.watch"));
        coordinator.handle(session, claims, "query.watch",
                objectMapper.createObjectNode().put("type", "query.watch").put("query_id", 7));

        verifyNoInteractions(queryReadAccessService);
    }

    @Test
    void aWatchPastTheSessionCapIsDropped() {
        var capped = new QueryWatchCoordinator(mockRegistry, queryReadAccessService);
        when(queryReadAccessService.canRead(queryId, claims.userId(), claims.organizationId(),
                claims.permissions())).thenReturn(true);
        when(mockRegistry.watch(queryId, claims.userId(), session)).thenReturn(false);

        capped.handle(session, claims, "query.watch", frame("query.watch", queryId.toString()));

        verify(mockRegistry).watch(queryId, claims.userId(), session);
    }

    @Test
    void aFailingAccessCheckNeverPropagates() {
        when(queryReadAccessService.canRead(queryId, claims.userId(), claims.organizationId(),
                claims.permissions())).thenThrow(new IllegalStateException("db down"));

        coordinator.handle(session, claims, "query.watch", frame("query.watch", queryId.toString()));

        assertThat(registry.watchers(queryId)).isEmpty();
    }

    @Test
    void onSessionClosedEvictsItsWatches() {
        registry.watch(queryId, claims.userId(), session);

        coordinator.onSessionClosed(session);

        assertThat(registry.watchers(queryId)).isEmpty();
    }

    private JsonNode frame(String type, String queryIdValue) {
        return objectMapper.createObjectNode().put("type", type).put("query_id", queryIdValue);
    }
}
