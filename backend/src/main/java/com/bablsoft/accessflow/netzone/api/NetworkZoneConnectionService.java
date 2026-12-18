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
     * {@code client}. A {@code null} client is treated as an unknown network.
     */
    <T> T callAs(NetworkZoneClient client, JwtClaims claims, Supplier<T> action);

    /** {@link #callAs(NetworkZoneClient, JwtClaims, Supplier)} for an action with no result. */
    default void runAs(NetworkZoneClient client, JwtClaims claims, Runnable action) {
        callAs(client, claims, () -> {
            action.run();
            return null;
        });
    }
}
