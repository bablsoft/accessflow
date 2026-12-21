package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.netzone.api.NetworkZoneConnectionService;
import com.bablsoft.accessflow.netzone.api.NetworkZoneStatus;
import com.bablsoft.accessflow.netzone.api.NetworkZoneStatusService;
import com.bablsoft.accessflow.security.api.JwtClaims;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;

/**
 * The self-check behind {@code GET /network-zone/me}. A {@code NETWORK_ZONE_MANAGE} holder sees the
 * whole classification — peer, client address, matched zone, reachable environments — even while
 * zones are off, so a configuration can be checked before it is switched on. Anyone else sees only
 * whether zones are on and bind them, and, while they do, the zone they are in and the environments
 * they can reach: nothing about addresses, and no classification that is not being applied.
 */
@Service
class DefaultNetworkZoneStatusService implements NetworkZoneStatusService {

    private final DefaultNetworkZoneSettingsService settingsService;
    private final NetworkZoneConnectionService connections;

    DefaultNetworkZoneStatusService(DefaultNetworkZoneSettingsService settingsService,
                                    NetworkZoneConnectionService connections) {
        this.settingsService = settingsService;
        this.connections = connections;
    }

    @Override
    public NetworkZoneStatus current(JwtClaims caller) {
        var client = connections.currentClient();
        return status(client.peer(), client.forwardedFor(), caller);
    }

    @Override
    public NetworkZoneStatus status(String remoteAddress, List<String> forwardedFor, JwtClaims caller) {
        if (caller.organizationId() == null) {
            return new NetworkZoneStatus(false, false, null, null, null, Set.of(), null);
        }
        var zones = settingsService.compiled(caller.organizationId());
        var decision = zones.resolve(remoteAddress, forwardedFor);
        boolean restricted = zones.appliesTo(caller);
        if (caller.has(Permission.NETWORK_ZONE_MANAGE)) {
            return new NetworkZoneStatus(zones.enabled(), restricted, remoteAddress, decision.clientIp(),
                    decision.zone(), decision.allowedEnvironments(),
                    zones.ignoresForwardedFor(remoteAddress, forwardedFor));
        }
        return restricted
                ? new NetworkZoneStatus(true, true, null, null, decision.zone(), decision.allowedEnvironments(), null)
                : new NetworkZoneStatus(zones.enabled(), false, null, null, null, Set.of(), null);
    }
}
