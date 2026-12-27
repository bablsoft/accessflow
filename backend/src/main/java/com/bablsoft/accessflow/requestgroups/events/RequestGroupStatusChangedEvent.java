package com.bablsoft.accessflow.requestgroups.events;

import com.bablsoft.accessflow.requestgroups.api.RequestGroupStatus;

import java.util.UUID;

/**
 * Published from the single state-transition chokepoint on every group status change.
 *
 * <p>Published with no transaction open for the transitions of a run and for a review timeout,
 * and inside one for the rest. A consumer must therefore not be an after-commit-only listener
 * ({@code @ApplicationModuleListener}): that kind never runs for it.
 */
public record RequestGroupStatusChangedEvent(
        UUID requestGroupId, UUID submitterId, RequestGroupStatus oldStatus,
        RequestGroupStatus newStatus) {
}
