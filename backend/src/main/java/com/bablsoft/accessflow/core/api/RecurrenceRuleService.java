package com.bablsoft.accessflow.core.api;

import java.time.Duration;
import java.time.Instant;

/**
 * Evaluates the recurrence rule of a recurring query (#627) or API request (#979) series. A rule is
 * either an ISO-8601 duration ({@code PT6H}) or a 6-field cron expression evaluated in UTC
 * ({@code 0 0 8 * * MON}). Every method throws {@link IllegalArgumentException} for an unusable rule.
 */
public interface RecurrenceRuleService {

    /** @throws IllegalArgumentException when {@code rule} is blank, malformed or not positive. */
    void validate(String rule);

    /** The first occurrence strictly after {@code base}, or {@code null} when there is none. */
    Instant firstAfter(String rule, Instant base);

    /**
     * The smallest gap between the occurrences following {@code from}, or {@code null} when fewer
     * than two remain.
     */
    Duration minGap(String rule, Instant from);
}
