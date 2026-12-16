package com.bablsoft.accessflow.netzone.api;

import java.util.UUID;

/** Reads and replaces an organization's network-zone settings. */
public interface NetworkZoneSettingsService {

    NetworkZoneSettings get(UUID organizationId);

    /**
     * Validates and replaces the settings; takes effect on the next request.
     *
     * @throws NetworkZoneSettingsInvalidException on a malformed CIDR, unknown environment, or a
     *         blank / duplicate zone name
     */
    NetworkZoneSettings update(UUID organizationId, NetworkZoneSettings settings, UUID actorUserId);
}
