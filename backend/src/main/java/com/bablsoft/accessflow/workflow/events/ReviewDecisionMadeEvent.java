package com.bablsoft.accessflow.workflow.events;

import com.bablsoft.accessflow.core.api.DecisionType;

import java.util.UUID;

/**
 * Published whenever a reviewer makes a decision on a query — approve, reject, or request
 * changes. Unlike the existing {@code QueryApprovedEvent}/{@code QueryRejectedEvent} pair,
 * this fires on every non-replay decision (not only the terminal one) and includes the
 * comment, so the realtime channel can echo the decision to the submitter immediately.
 *
 * <p>Published with no transaction open by a bulk decision, and inside one by a single decision.
 * A consumer must therefore not be an after-commit-only listener
 * ({@code @ApplicationModuleListener}): that kind never runs for it.
 */
public record ReviewDecisionMadeEvent(
        UUID queryRequestId,
        UUID submitterId,
        UUID reviewerId,
        DecisionType decision,
        String comment) {
}
