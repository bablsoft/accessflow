package com.bablsoft.accessflow.core.events;

import java.util.UUID;

/**
 * Reviewers of a query still awaiting review are to be reminded: on its plan's
 * {@code nudge_interval_hours} cadence (#622) or by its submitter (#1455). {@code last_nudged_at} is stamped in the same transaction,
 * so the cadence survives restarts and cannot double-fire across replicas.
 */
public record QueryReviewNudgedEvent(UUID queryRequestId) {
}
