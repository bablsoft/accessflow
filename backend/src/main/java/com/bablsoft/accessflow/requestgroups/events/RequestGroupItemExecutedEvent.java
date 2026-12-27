package com.bablsoft.accessflow.requestgroups.events;

import com.bablsoft.accessflow.requestgroups.api.RequestGroupItemStatus;

import java.util.UUID;

/**
 * Published after each member finishes (or is skipped) during the ordered group run.
 *
 * <p>Published with no transaction open: the run holds none. A consumer must therefore not be an
 * after-commit-only listener ({@code @ApplicationModuleListener}): that kind never runs for it.
 */
public record RequestGroupItemExecutedEvent(
        UUID requestGroupId, UUID itemId, UUID submitterId, int sequenceOrder,
        RequestGroupItemStatus status) {
}
