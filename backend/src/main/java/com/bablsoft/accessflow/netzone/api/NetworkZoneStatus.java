package com.bablsoft.accessflow.netzone.api;

import java.util.Set;

/**
 * How one request was classified. Callers holding {@code NETWORK_ZONE_MANAGE} get every field;
 * anyone else gets only {@code enabled} and {@code restricted}, plus {@code zone} and
 * {@code allowedEnvironments} while the restriction binds them.
 *
 * @param restricted    whether the zone restriction actually applies to this caller (enabled, and
 *                      the caller is not an exempt administrator)
 * @param remoteAddress the TCP peer, only for callers holding {@code NETWORK_ZONE_MANAGE};
 *                      {@code null} otherwise, and also when the server could not read it
 * @param clientIp      the address classified, only for callers holding {@code NETWORK_ZONE_MANAGE}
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
