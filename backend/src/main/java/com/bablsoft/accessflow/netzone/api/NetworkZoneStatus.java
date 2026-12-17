package com.bablsoft.accessflow.netzone.api;

import java.util.Set;

/**
 * How one request was classified.
 *
 * @param restricted    whether the zone restriction actually applies to this caller (enabled, and
 *                      the caller is not an exempt administrator)
 * @param remoteAddress the TCP peer, only for callers holding {@code NETWORK_ZONE_MANAGE};
 *                      {@code null} otherwise
 * @param forwardedForIgnored whether the request carried {@code X-Forwarded-For} from a peer that is
 *                      not a trusted proxy, so the header was not used; only for callers holding
 *                      {@code NETWORK_ZONE_MANAGE}, {@code null} otherwise
 */
public record NetworkZoneStatus(boolean enabled, boolean restricted, String remoteAddress, String clientIp,
                                String zone, Set<String> allowedEnvironments, Boolean forwardedForIgnored) {

    public NetworkZoneStatus {
        allowedEnvironments = allowedEnvironments == null ? Set.of() : Set.copyOf(allowedEnvironments);
    }
}
