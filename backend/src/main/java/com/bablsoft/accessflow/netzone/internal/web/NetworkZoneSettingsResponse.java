package com.bablsoft.accessflow.netzone.internal.web;

import com.bablsoft.accessflow.netzone.api.NetworkZoneSettings;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsWarning;

import java.time.Instant;
import java.util.List;

record NetworkZoneSettingsResponse(boolean enabled, boolean restrictAdmins, List<String> trustedProxies,
                                   List<Zone> zones, List<String> unmatchedEnvironments, Instant updatedAt,
                                   Long version, List<Warning> warnings) {

    record Zone(String name, List<String> cidrs, List<String> environments) {
    }

    /** Accepted but worth a look, e.g. {@code TRUSTED_PROXY_BROAD}; localised by the client from {@code code}. */
    record Warning(String code, String value) {
    }

    static NetworkZoneSettingsResponse from(NetworkZoneSettings s, List<NetworkZoneSettingsWarning> warnings) {
        return new NetworkZoneSettingsResponse(s.enabled(), s.restrictAdmins(), s.trustedProxies(),
                s.zones().stream().map(z -> new Zone(z.name(), z.cidrs(), z.environments())).toList(),
                s.unmatchedEnvironments(), s.updatedAt(), s.version(),
                warnings.stream().map(w -> new Warning(w.code(), w.value())).toList());
    }
}
