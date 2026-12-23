package com.bablsoft.accessflow.api.internal;

import java.util.List;

/** A preset with the outcome each of its items would have in one organization. */
public record GovernancePresetPreview(GovernancePresetKey key, List<GovernancePresetItemPreview> items) {

    public GovernancePresetPreview {
        items = List.copyOf(items);
    }
}
