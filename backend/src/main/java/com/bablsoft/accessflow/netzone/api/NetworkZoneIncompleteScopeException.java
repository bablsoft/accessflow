package com.bablsoft.accessflow.netzone.api;

/**
 * A report or export would cover datasources the caller's network zone cannot reach. Rather than
 * return a silently narrowed document, the request is refused; narrowing it to reachable
 * datasources, or running it from a network that reaches them all, succeeds.
 */
public class NetworkZoneIncompleteScopeException extends RuntimeException {

    public NetworkZoneIncompleteScopeException() {
        super("Report or export covers datasources outside the caller's network zone");
    }
}
