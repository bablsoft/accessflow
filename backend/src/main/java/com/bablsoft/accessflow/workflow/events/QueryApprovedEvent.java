package com.bablsoft.accessflow.workflow.events;

import java.util.UUID;

/**
 * Published when a human reviewer's approval brings a query to terminal {@code APPROVED} state
 * (final stage threshold met). The audit and notifications modules are the planned consumers.
 *
 * <p>Published with no transaction open by a bulk decision, and inside one by a single decision.
 * A consumer must therefore not be an after-commit-only listener
 * ({@code @ApplicationModuleListener}): that kind never runs for it.
 */
public record QueryApprovedEvent(UUID queryRequestId, UUID reviewerId) {
}
