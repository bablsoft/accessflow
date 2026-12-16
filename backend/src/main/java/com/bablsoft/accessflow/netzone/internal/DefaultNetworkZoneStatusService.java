package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.netzone.api.NetworkZoneStatus;
import com.bablsoft.accessflow.netzone.api.NetworkZoneStatusService;
import com.bablsoft.accessflow.security.api.JwtClaims;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
class DefaultNetworkZoneStatusService implements NetworkZoneStatusService {

    private final DefaultNetworkZoneSettingsService settingsService;

    DefaultNetworkZoneStatusService(DefaultNetworkZoneSettingsService settingsService) {
        this.settingsService = settingsService;
    }

    @Override
    public NetworkZoneStatus status(String remoteAddress, List<String> forwardedFor, JwtClaims caller) {
        var zones = settingsService.compiled(caller.organizationId());
        var decision = zones.resolve(remoteAddress, forwardedFor);
        return new NetworkZoneStatus(zones.enabled(), zones.appliesTo(caller),
                remoteAddress, decision.clientIp(), decision.zone(), decision.allowedEnvironments());
    }
}
