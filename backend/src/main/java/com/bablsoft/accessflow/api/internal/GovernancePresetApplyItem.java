package com.bablsoft.accessflow.api.internal;

import java.util.UUID;

/**
 * What applying a preset did with one of its items.
 *
 * @param skipReason {@code null} unless the item was skipped
 * @param id         the created object, or the existing one that caused the skip
 */
public record GovernancePresetApplyItem(
        GovernancePresetDefinition definition,
        GovernancePresetApplyStatus status,
        GovernancePresetSkipReason skipReason,
        UUID id) {

    static GovernancePresetApplyItem created(GovernancePresetDefinition definition, UUID id) {
        return new GovernancePresetApplyItem(definition, GovernancePresetApplyStatus.CREATED, null, id);
    }

    static GovernancePresetApplyItem skipped(GovernancePresetItemPreview preview) {
        return new GovernancePresetApplyItem(preview.definition(), GovernancePresetApplyStatus.SKIPPED,
                preview.skipReason(), preview.existingId());
    }
}
