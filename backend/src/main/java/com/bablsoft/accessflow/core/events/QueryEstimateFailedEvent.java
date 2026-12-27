package com.bablsoft.accessflow.core.events;

import java.util.UUID;

/**
 * Published when the pre-flight cost estimate (issue AF-624) hit an unexpected error — the
 * sentinel {@code query_estimates} row is persisted with {@code failed=true} and this event lets
 * the realtime module refresh open detail views so the failure surface renders.
 *
 * <p>Published with no transaction open when the submission listener or the bytes-scanned cap
 * check at execution computes the estimate, and inside one when the AI analyzer or the review
 * state machine does. A consumer must therefore not be an after-commit-only listener
 * ({@code @ApplicationModuleListener}): that kind never runs for it.
 */
public record QueryEstimateFailedEvent(UUID queryRequestId, String reason) {
}
