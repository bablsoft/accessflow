package com.bablsoft.accessflow.api.internal;

import java.util.List;

/**
 * Every preset previewed for one organization.
 *
 * @param hasDatasources whether the organization already has a datasource, in which case the
 *                       organization-wide policies and the default ruleset take effect on it at once
 */
public record GovernancePresetOverview(boolean hasDatasources, List<GovernancePresetPreview> presets) {

    public GovernancePresetOverview {
        presets = List.copyOf(presets);
    }
}
