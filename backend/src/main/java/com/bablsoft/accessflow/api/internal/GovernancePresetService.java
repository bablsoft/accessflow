package com.bablsoft.accessflow.api.internal;

import java.util.UUID;

/** Read side of the quick-start governance presets (#1434). */
public interface GovernancePresetService {

    /**
     * Every preset, with what applying it to the organization would create and what it would skip.
     * Writes nothing.
     */
    GovernancePresetOverview preview(UUID organizationId);
}
