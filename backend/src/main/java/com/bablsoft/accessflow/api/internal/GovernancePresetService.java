package com.bablsoft.accessflow.api.internal;

import java.util.UUID;

/** The quick-start governance presets: preview (#1434) and apply (#1435). */
public interface GovernancePresetService {

    /**
     * Every preset, with what applying it to the organization would create and what it would skip.
     * Writes nothing.
     */
    GovernancePresetOverview preview(UUID organizationId);

    /**
     * Creates every object of the preset the organization does not have yet, in one transaction, and
     * changes nothing that exists. New routing policies go after the organization's last one. A
     * concurrent writer that takes a priority or the default ruleset first surfaces as the owning
     * module's own conflict exception, and nothing is created. Review plan names have no unique
     * index, so two writers that overlap can both create a plan of the same name.
     *
     * @throws GovernancePresetNotFoundException when no preset has this key
     */
    GovernancePresetApplyResult apply(UUID organizationId, String key);
}
