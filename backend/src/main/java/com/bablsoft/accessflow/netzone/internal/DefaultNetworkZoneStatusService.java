package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.netzone.api.NetworkZoneStatus;
import com.bablsoft.accessflow.netzone.api.NetworkZoneStatusService;
import com.bablsoft.accessflow.security.api.JwtClaims;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;

@Service
class DefaultNetworkZoneStatusService implements NetworkZoneStatusService {

    private final DefaultNetworkZoneSettingsService settingsService;

    DefaultNetworkZoneStatusService(DefaultNetworkZoneSettingsService settingsService) {
        this.settingsService = settingsService;
    }

    @Override
    public NetworkZoneStatus status(String remoteAddress, List<String> forwardedFor, JwtClaims caller) {
        // The TCP peer is infrastructure detail (usually the reverse proxy); only the people who
        // configure trusted proxies need to see it.
        boolean manager = caller.has(Permission.NETWORK_ZONE_MANAGE);
        var peer = manager ? remoteAddress : null;
        if (caller.organizationId() == null) {
            return new NetworkZoneStatus(false, false, peer, remoteAddress, null, Set.of(), null);
        }
        var zones = settingsService.compiled(caller.organizationId());
        var decision = zones.resolve(remoteAddress, forwardedFor);
        var ignored = manager ? zones.ignoresForwardedFor(remoteAddress, forwardedFor) : null;
        return new NetworkZoneStatus(zones.enabled(), zones.appliesTo(caller),
                peer, decision.clientIp(), decision.zone(), decision.allowedEnvironments(), ignored);
    }
}
