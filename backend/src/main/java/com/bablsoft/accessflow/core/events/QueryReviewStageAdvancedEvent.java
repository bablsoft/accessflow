package com.bablsoft.accessflow.core.events;

import java.util.UUID;

/**
 * An approval completed a non-final stage of a multi-stage review plan (#1365): the query stays
 * {@code PENDING_REVIEW} and the next stage's approvers are now the ones it waits on. Carries the
 * stage that completed rather than the new one — the state service does not know the plan, and
 * consumers derive the next stage as the lowest plan stage above it.
 */
public record QueryReviewStageAdvancedEvent(UUID queryRequestId, int completedStage) {
}
