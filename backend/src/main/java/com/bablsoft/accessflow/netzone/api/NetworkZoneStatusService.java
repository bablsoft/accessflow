package com.bablsoft.accessflow.netzone.api;

import com.bablsoft.accessflow.security.api.JwtClaims;

import java.util.List;

/** Classifies a request under its organization's settings, for the self-check endpoint. */
public interface NetworkZoneStatusService {

    /**
     * @param remoteAddress the TCP peer of the request, or {@code null} when the server cannot tell
     *                      it for certain — then nothing is reachable
     * @param forwardedFor  every {@code X-Forwarded-For} header value, in arrival order
     * @param caller        the signed-in caller
     */
    NetworkZoneStatus status(String remoteAddress, List<String> forwardedFor, JwtClaims caller);

    /** {@link #status} for the HTTP request on the current thread, read as zone enforcement reads it. */
    NetworkZoneStatus current(JwtClaims caller);
}
