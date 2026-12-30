package com.bablsoft.accessflow.deploygov.events;

import java.util.UUID;

/**
 * Published by {@code DeploymentRequestStateService} (#985) when a {@code PENDING_REVIEW}
 * deployment request is re-nudged on its resolved review plan's
 * {@code nudge_interval_hours}, or by its submitter (#1455). Notify-only: it never touches eligibility or the
 * decision path.
 */
public record DeploymentReviewNudgedEvent(UUID deploymentRequestId) {
}
