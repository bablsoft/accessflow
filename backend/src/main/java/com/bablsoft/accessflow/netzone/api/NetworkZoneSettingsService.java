package com.bablsoft.accessflow.netzone.api;

import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import java.util.List;
import java.util.UUID;

/** Reads and replaces an organization's network-zone settings. */
public interface NetworkZoneSettingsService {

    NetworkZoneSettings get(UUID organizationId);

    /**
     * Validates and replaces the settings. {@code settings.version()} must be the version last read
     * ({@code null} when the organization never saved any). The change applies on this replica once
     * the write commits and on other replicas within the compiled-settings cache lifetime (30 s).
     * The {@code NETWORK_ZONE_SETTINGS_UPDATED} audit row is written before the save commits: if it
     * cannot be written, nothing is saved. The audit log commits on its own connection, so a save
     * that is then rolled back is followed by a {@code NETWORK_ZONE_SETTINGS_UPDATE_REVERTED} row;
     * a commit reported as unknown is logged at ERROR instead. A connection lost during
     * {@code COMMIT} counts as rolled back, although the server may have committed.
     *
     * @return the settings before and after the write, for the audit trail, and the warnings about
     *         the saved settings
     * @throws NetworkZoneSettingsInvalidException on a malformed CIDR, unknown environment, a
     *         blank / duplicate zone name, a CIDR used by two zones, or trusted proxies that together
     *         cover every IPv4 or every IPv6 address
     * @throws NetworkZoneSettingsConcurrentUpdateException when the stored version is not the one
     *         read, or a concurrent first save won
     */
    NetworkZoneSettingsChange update(UUID organizationId, NetworkZoneSettings settings, UUID actorUserId,
                                     RequestAuditContext auditContext);

    /** Warnings about accepted settings (empty when they do not compile). */
    List<NetworkZoneSettingsWarning> warnings(NetworkZoneSettings settings);
}
