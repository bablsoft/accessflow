package com.bablsoft.accessflow.netzone.internal.web;

import com.bablsoft.accessflow.netzone.api.NetworkZoneSettings;

import java.time.Instant;
import java.util.List;

record NetworkZoneSettingsResponse(boolean enabled, boolean restrictAdmins, List<String> trustedProxies,
                                   List<Zone> zones, List<String> unmatchedEnvironments, Instant updatedAt,
                                   Long version) {

    record Zone(String name, List<String> cidrs, List<String> environments) {
    }

    static NetworkZoneSettingsResponse from(NetworkZoneSettings s) {
        return new NetworkZoneSettingsResponse(s.enabled(), s.restrictAdmins(), s.trustedProxies(),
                s.zones().stream().map(z -> new Zone(z.name(), z.cidrs(), z.environments())).toList(),
                s.unmatchedEnvironments(), s.updatedAt(), s.version());
    }
}
