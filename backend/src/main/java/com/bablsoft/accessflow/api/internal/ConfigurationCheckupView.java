package com.bablsoft.accessflow.api.internal;

import com.bablsoft.accessflow.core.api.ConfigurationAreaState;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;

import java.time.Instant;
import java.util.List;

/**
 * Result of one configuration checkup. {@link #checks} holds every declared check exactly once,
 * ordered by severity and then by enum order; {@link #areas} is in enum order.
 */
public record ConfigurationCheckupView(
        Instant evaluatedAt,
        Summary summary,
        List<ConfigurationAreaState> areas,
        List<CheckResult> checks) {

    /** Findings of failed checks per severity, counted before {@link CheckResult#findings} is capped. */
    public record Summary(int critical, int warning, int info) {
    }

    /** {@code findingCount} is the true total; {@code findings} may be a capped prefix of it. */
    public record CheckResult(
            ConfigurationCheck check,
            ConfigurationCheckStatus status,
            int findingCount,
            List<ConfigurationFinding> findings) {
    }
}
