package com.bablsoft.accessflow.netzone.api;

import java.time.Instant;
import java.util.List;

/**
 * An organization's network-zone configuration.
 *
 * @param enabled               whether requests are restricted by client network at all
 * @param restrictAdmins        whether {@code ADMIN} users are restricted too
 * @param trustedProxies        CIDRs of reverse proxies whose {@code X-Forwarded-For} is believed
 * @param zones                 the zones; when several match, the longest prefix wins
 * @param unmatchedEnvironments environments reachable from an address no zone covers
 * @param updatedAt             last change, or {@code null} when never saved
 * @param version               optimistic-lock version of the stored row, or {@code null} when never
 *                              saved; a write must carry the version it read
 */
public record NetworkZoneSettings(boolean enabled, boolean restrictAdmins, List<String> trustedProxies,
                                  List<NetworkZoneRule> zones, List<String> unmatchedEnvironments,
                                  Instant updatedAt, Long version) {

    public NetworkZoneSettings {
        trustedProxies = trustedProxies == null ? List.of() : List.copyOf(trustedProxies);
        zones = zones == null ? List.of() : List.copyOf(zones);
        unmatchedEnvironments = unmatchedEnvironments == null ? List.of() : List.copyOf(unmatchedEnvironments);
    }

    /** What an organization that never saved settings gets: off, admins restricted once on. */
    public static NetworkZoneSettings defaults() {
        return new NetworkZoneSettings(false, true, List.of(), List.of(), List.of(), null, null);
    }
}
