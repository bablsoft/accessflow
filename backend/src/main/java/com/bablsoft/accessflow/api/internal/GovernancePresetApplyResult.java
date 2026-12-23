package com.bablsoft.accessflow.api.internal;

import java.util.List;

/** The outcome of applying a preset, one entry per item of the preset and in the same order. */
public record GovernancePresetApplyResult(GovernancePresetKey key, List<GovernancePresetApplyItem> items) {

    public GovernancePresetApplyResult {
        items = List.copyOf(items);
    }
}
