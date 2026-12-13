package com.bablsoft.accessflow.realtime.internal.ws;

import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Tracks which WebSocket sessions have a query's detail page open ({@code query.watch}), so a
 * decision or status change reaches exactly the readers looking at that query rather than every
 * holder of {@code QUERY_VIEW_ALL} (#1366). Entries exist only while a session watches; the last
 * unwatch drops the query's entry.
 *
 * <p>Per-node and in-memory, like {@link SessionRegistry} and {@link CollaborationRoomRegistry}.
 */
@Component
public class QueryWatchRegistry {

    /** Upper bound on the queries one session may watch — a page watches one. */
    static final int MAX_WATCHES_PER_SESSION = 50;

    /** One watching session and the user it belongs to. */
    public record Watcher(UUID userId, WebSocketSession session) {
    }

    private final ConcurrentMap<UUID, Map<String, Watcher>> watchersByQuery = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Set<UUID>> queriesBySession = new ConcurrentHashMap<>();

    /** Registers the watch; {@code false} when the session is at its cap or already closed. */
    public boolean watch(UUID queryId, UUID userId, WebSocketSession session) {
        var watched = queriesBySession.computeIfAbsent(session.getId(),
                id -> ConcurrentHashMap.newKeySet());
        synchronized (watched) {
            if (!watched.contains(queryId) && watched.size() >= MAX_WATCHES_PER_SESSION) {
                return false;
            }
            watched.add(queryId);
        }
        watchersByQuery.compute(queryId, (id, watchers) -> {
            var result = watchers == null ? new ConcurrentHashMap<String, Watcher>() : watchers;
            result.put(session.getId(), new Watcher(userId, session));
            return result;
        });
        // The socket may have closed — and removeSession run — between the two maps; a watch
        // registered after that would never be evicted.
        if (!session.isOpen()) {
            removeSession(session);
            removeWatcher(queryId, session.getId());
            return false;
        }
        return true;
    }

    public void unwatch(UUID queryId, WebSocketSession session) {
        var watched = queriesBySession.get(session.getId());
        if (watched != null) {
            synchronized (watched) {
                watched.remove(queryId);
                if (watched.isEmpty()) {
                    queriesBySession.remove(session.getId(), watched);
                }
            }
        }
        removeWatcher(queryId, session.getId());
    }

    /** Drops every watch a closed session held. */
    public void removeSession(WebSocketSession session) {
        var watched = queriesBySession.remove(session.getId());
        if (watched == null) {
            return;
        }
        for (var queryId : Set.copyOf(watched)) {
            removeWatcher(queryId, session.getId());
        }
    }

    public List<Watcher> watchers(UUID queryId) {
        var watchers = watchersByQuery.get(queryId);
        return watchers == null ? List.of() : List.copyOf(watchers.values());
    }

    private void removeWatcher(UUID queryId, String sessionId) {
        watchersByQuery.computeIfPresent(queryId, (id, watchers) -> {
            watchers.remove(sessionId);
            return watchers.isEmpty() ? null : watchers;
        });
    }
}
