package com.bablsoft.accessflow.netzone.api;

import java.util.Set;

/**
 * How one request was classified.
 *
 * @param restricted whether the zone restriction actually applies to this caller (enabled, and
 *                   the caller is not an exempt administrator)
 */
public record NetworkZoneStatus(boolean enabled, boolean restricted, String remoteAddress, String clientIp,
                                String zone, Set<String> allowedEnvironments) {

    public NetworkZoneStatus {
        allowedEnvironments = allowedEnvironments == null ? Set.of() : Set.copyOf(allowedEnvironments);
    }
}
