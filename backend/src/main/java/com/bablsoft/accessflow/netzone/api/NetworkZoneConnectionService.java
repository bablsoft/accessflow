package com.bablsoft.accessflow.netzone.api;

import com.bablsoft.accessflow.security.api.JwtClaims;

import java.util.function.Supplier;

/**
 * Applies network zones to work that runs outside an HTTP request but on behalf of a connection a
 * client opened over HTTP, such as WebSocket frames. The client is captured while the upgrade
 * request is being handled, and every frame then runs as that client and user.
 */
public interface NetworkZoneConnectionService {

    /**
     * The client of the HTTP request on the current thread. Outside a request, or when the peer
     * could not be observed, the client carries a {@code null} peer.
     */
    NetworkZoneClient currentClient();

    /**
     * Runs {@code action} with zones applied as if {@code claims} had made the call from
     * {@code client}. A {@code null} client is treated as an unknown network. The zone of an HTTP
     * request on the current thread is replaced for the duration, not narrowed: only call this
     * where no request is in flight, as {@code realtime} does for WebSocket frames.
     */
    <T> T callAs(NetworkZoneClient client, JwtClaims claims, Supplier<T> action);

    /**
     * Whether a connection {@code claims} opened from {@code client} may be told about
     * {@code subject}: {@code true} when no zone restricts the user, otherwise whether the zone
     * reaches every datasource the subject touches. A subject that cannot be resolved, or that
     * belongs to another organization, is not reachable. The settings are read from the same
     * short-lived cache as requests, so a change applies to open connections within that window.
     */
    boolean reaches(NetworkZoneClient client, JwtClaims claims, NetworkZoneSubject subject);

    /** {@link #callAs(NetworkZoneClient, JwtClaims, Supplier)} for an action with no result. */
    default void runAs(NetworkZoneClient client, JwtClaims claims, Runnable action) {
        callAs(client, claims, () -> {
            action.run();
            return null;
        });
    }
}
