package com.bablsoft.accessflow.netzone.internal.web;

import com.bablsoft.accessflow.netzone.api.NetworkZoneRule;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettings;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

record UpdateNetworkZoneSettingsRequest(
        @NotNull(message = "{validation.network_zone.enabled.required}") Boolean enabled,
        @NotNull(message = "{validation.network_zone.restrict_admins.required}") Boolean restrictAdmins,
        @Size(max = 50, message = "{validation.network_zone.trusted_proxies.size}")
        List<@NotNull(message = "{validation.network_zone.entry.required}")
             @Size(max = 64, message = "{validation.network_zone.entry.size}") String> trustedProxies,
        @Size(max = 50, message = "{validation.network_zone.zones.size}")
        List<@Valid @NotNull(message = "{validation.network_zone.entry.required}") Zone> zones,
        @Size(max = 5, message = "{validation.network_zone.environments.size}")
        List<@NotNull(message = "{validation.network_zone.entry.required}")
             @Size(max = 32, message = "{validation.network_zone.environment.size}") String> unmatchedEnvironments,
        Long version) {

    record Zone(
            @NotNull(message = "{validation.network_zone.zone_name.required}")
            @Size(min = 1, max = 64, message = "{validation.network_zone.zone_name.size}") String name,
            @NotNull(message = "{validation.network_zone.cidrs.required}")
            @Size(min = 1, max = 100, message = "{validation.network_zone.cidrs.size}")
            List<@NotNull(message = "{validation.network_zone.entry.required}")
                 @Size(max = 64, message = "{validation.network_zone.entry.size}") String> cidrs,
            @NotNull(message = "{validation.network_zone.environments.required}")
            @Size(max = 5, message = "{validation.network_zone.environments.size}")
            List<@NotNull(message = "{validation.network_zone.entry.required}")
                 @Size(max = 32, message = "{validation.network_zone.environment.size}") String> environments) {
    }

    NetworkZoneSettings toSettings() {
        var rules = zones == null ? List.<NetworkZoneRule>of()
                : zones.stream().map(z -> new NetworkZoneRule(z.name(), z.cidrs(), z.environments())).toList();
        return new NetworkZoneSettings(enabled, restrictAdmins, trustedProxies, rules, unmatchedEnvironments, null,
                version);
    }
}
