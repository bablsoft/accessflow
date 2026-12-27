package com.bablsoft.accessflow.core.events;

import java.util.UUID;

/**
 * Published after a pre-flight cost estimate (issue AF-624) has been computed and persisted for a
 * submitted query — on both the supported and the gracefully-degraded (engine has no plan concept)
 * paths. Consumed by the realtime module to push the {@code query.estimate_complete} WebSocket
 * event so open detail views refetch.
 *
 * <p>Published with no transaction open when the submission listener or the bytes-scanned cap
 * check at execution computes the estimate, and inside one when the AI analyzer or the review
 * state machine does. A consumer must therefore not be an after-commit-only listener
 * ({@code @ApplicationModuleListener}): that kind never runs for it.
 */
public record QueryEstimateCompletedEvent(UUID queryRequestId, UUID queryEstimateId,
                                          boolean supported) {
}
