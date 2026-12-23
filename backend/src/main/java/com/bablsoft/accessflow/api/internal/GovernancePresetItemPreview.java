package com.bablsoft.accessflow.api.internal;

import java.util.UUID;

/**
 * What applying a preset would do with one of its items.
 *
 * @param skipReason {@code null} unless the item is skipped
 * @param existingId the object that causes the skip; {@code null} unless the item is skipped
 */
public record GovernancePresetItemPreview(
        GovernancePresetDefinition definition,
        GovernancePresetItemStatus status,
        GovernancePresetSkipReason skipReason,
        UUID existingId) {

    static GovernancePresetItemPreview willCreate(GovernancePresetDefinition definition) {
        return new GovernancePresetItemPreview(definition, GovernancePresetItemStatus.WILL_CREATE,
                null, null);
    }

    static GovernancePresetItemPreview skipped(GovernancePresetDefinition definition,
                                               GovernancePresetSkipReason reason, UUID existingId) {
        return new GovernancePresetItemPreview(definition, GovernancePresetItemStatus.SKIPPED,
                reason, existingId);
    }
}
