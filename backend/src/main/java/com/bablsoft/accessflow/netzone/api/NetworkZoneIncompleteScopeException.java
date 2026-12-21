package com.bablsoft.accessflow.netzone.api;

/**
 * A report or export would cover datasources the caller's network zone cannot reach, or a list
 * that has to be filtered by zone is too long to filter whole. Rather than return a silently
 * narrowed document or a cut list, the request is refused; narrowing it to reachable datasources,
 * or running it from a network that reaches them all, succeeds.
 */
public class NetworkZoneIncompleteScopeException extends RuntimeException {

    private final boolean listTooLong;

    /** A report or export that covers unreachable datasources. */
    public NetworkZoneIncompleteScopeException() {
        this(false);
    }

    /** A list too long to filter by zone, rather than a report or export. */
    public static NetworkZoneIncompleteScopeException forList() {
        return new NetworkZoneIncompleteScopeException(true);
    }

    private NetworkZoneIncompleteScopeException(boolean listTooLong) {
        super(listTooLong
                ? "List is too long to filter by the caller's network zone"
                : "Report or export covers datasources outside the caller's network zone");
        this.listTooLong = listTooLong;
    }

    public boolean isListTooLong() {
        return listTooLong;
    }
}
