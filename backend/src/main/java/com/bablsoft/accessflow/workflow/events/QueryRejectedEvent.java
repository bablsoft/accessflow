package com.bablsoft.accessflow.workflow.events;

import java.util.UUID;

/**
 * Published when a reviewer rejects a query (any single rejection at any stage transitions the
 * query to terminal {@code REJECTED}).
 *
 * <p>Published with no transaction open by a bulk decision, and inside one by a single decision.
 * A consumer must therefore not be an after-commit-only listener
 * ({@code @ApplicationModuleListener}): that kind never runs for it.
 */
public record QueryRejectedEvent(UUID queryRequestId, UUID reviewerId) {
}
