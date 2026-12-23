package com.bablsoft.accessflow.api.internal.web;

import com.bablsoft.accessflow.api.internal.GovernancePresetApplyItem;
import com.bablsoft.accessflow.api.internal.GovernancePresetApplyResult;
import com.bablsoft.accessflow.api.internal.GovernancePresetApplyStatus;
import com.bablsoft.accessflow.api.internal.GovernancePresetItemKind;
import com.bablsoft.accessflow.api.internal.GovernancePresetKey;
import com.bablsoft.accessflow.api.internal.GovernancePresetSkipReason;

import java.util.List;
import java.util.UUID;

record GovernancePresetApplyResponse(GovernancePresetKey key, List<Item> items) {

    static GovernancePresetApplyResponse from(GovernancePresetApplyResult result) {
        return new GovernancePresetApplyResponse(result.key(),
                result.items().stream().map(Item::from).toList());
    }

    /** {@code id} is the created object, or the existing one that caused the skip. */
    record Item(String itemKey, GovernancePresetItemKind kind, String name,
                GovernancePresetApplyStatus status, GovernancePresetSkipReason skipReason, UUID id) {

        static Item from(GovernancePresetApplyItem item) {
            var definition = item.definition();
            return new Item(definition.itemKey(), definition.kind(), definition.name(),
                    item.status(), item.skipReason(), item.id());
        }
    }
}
