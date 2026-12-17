package com.bablsoft.accessflow.netzone.api;

import java.util.UUID;

/** Reads and replaces an organization's network-zone settings. */
public interface NetworkZoneSettingsService {

    NetworkZoneSettings get(UUID organizationId);

    /**
     * Validates and replaces the settings. {@code settings.version()} must be the version last read
     * ({@code null} when the organization never saved any). The change applies on this replica from
     * the next request and on other replicas within the compiled-settings cache lifetime (30 s).
     *
     * @return the settings before and after the write, for the audit trail
     * @throws NetworkZoneSettingsInvalidException on a malformed CIDR, unknown environment, a
     *         blank / duplicate zone name, or a CIDR used by two zones
     * @throws NetworkZoneSettingsConcurrentUpdateException when the stored version is not the one
     *         read, or a concurrent first save won
     */
    NetworkZoneSettingsChange update(UUID organizationId, NetworkZoneSettings settings, UUID actorUserId);
}
