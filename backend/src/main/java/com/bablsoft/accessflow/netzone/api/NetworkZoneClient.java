package com.bablsoft.accessflow.netzone.api;

import java.util.List;

/**
 * The network a connection came from, as observed when it was opened: the socket peer and the
 * {@code X-Forwarded-For} values exactly as received. A {@code null} peer means it could not be
 * observed, and nothing restricted is reachable from it.
 */
public record NetworkZoneClient(String peer, List<String> forwardedFor) {

    public NetworkZoneClient {
        forwardedFor = forwardedFor == null ? List.of() : List.copyOf(forwardedFor);
    }
}
