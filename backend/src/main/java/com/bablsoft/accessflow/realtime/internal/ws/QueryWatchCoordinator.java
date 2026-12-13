package com.bablsoft.accessflow.realtime.internal.ws;

import com.bablsoft.accessflow.security.api.JwtClaims;
import com.bablsoft.accessflow.workflow.api.QueryReadAccessService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.JsonNode;

import java.util.UUID;

/**
 * Server side of the {@code query.watch} / {@code query.unwatch} frames an open query detail page
 * sends (#1366). A watch is admitted under the same rule as {@code GET /queries/{id}} and answered
 * with nothing either way: a refused watch is indistinguishable from one on an unknown query, so
 * the socket is no better an existence oracle than the REST endpoint.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class QueryWatchCoordinator {

    static final String WATCH = "query.watch";
    static final String UNWATCH = "query.unwatch";

    private final QueryWatchRegistry watchRegistry;
    private final QueryReadAccessService queryReadAccessService;

    /** Whether {@code type} is one of this coordinator's frames. */
    public static boolean handles(String type) {
        return WATCH.equals(type) || UNWATCH.equals(type);
    }

    /** Routes one inbound frame. Never throws — a bad frame is logged and dropped. */
    public void handle(WebSocketSession session, JwtClaims claims, String type, JsonNode frame) {
        try {
            var queryId = queryId(frame);
            if (queryId == null) {
                return;
            }
            if (UNWATCH.equals(type)) {
                watchRegistry.unwatch(queryId, session);
            } else if (WATCH.equals(type)) {
                onWatch(session, claims, queryId);
            }
        } catch (RuntimeException ex) {
            log.warn("Failed to handle {} frame from session {}: {}", type, session.getId(),
                    ex.getMessage());
        }
    }

    public void onSessionClosed(WebSocketSession session) {
        watchRegistry.removeSession(session);
    }

    private void onWatch(WebSocketSession session, JwtClaims claims, UUID queryId) {
        if (!queryReadAccessService.canRead(queryId, claims.userId(), claims.organizationId(),
                claims.permissions())) {
            log.debug("Dropping query.watch on {} from user {}: not readable", queryId,
                    claims.userId());
            return;
        }
        if (!watchRegistry.watch(queryId, claims.userId(), session)) {
            log.debug("Dropping query.watch on {} from session {}: watch cap reached", queryId,
                    session.getId());
        }
    }

    private static UUID queryId(JsonNode frame) {
        var value = frame.get("query_id");
        if (value == null || !value.isString()) {
            return null;
        }
        try {
            return UUID.fromString(value.stringValue());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
