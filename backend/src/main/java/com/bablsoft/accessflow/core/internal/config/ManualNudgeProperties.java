package com.bablsoft.accessflow.core.internal.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Tuning for a submitter's manual reviewer nudge (#1455).
 *
 * @param cooldown minimum time between a request's submission or last reminder and the next manual
 *                 nudge. A zero or negative value stops the application from starting: it would
 *                 remove the only rate limit.
 */
@ConfigurationProperties("accessflow.core.manual-nudge")
public record ManualNudgeProperties(Duration cooldown) {

    public static final Duration DEFAULT_COOLDOWN = Duration.ofHours(4);

    public ManualNudgeProperties {
        if (cooldown == null) {
            cooldown = DEFAULT_COOLDOWN;
        } else if (!cooldown.isPositive()) {
            throw new IllegalArgumentException(
                    "accessflow.core.manual-nudge.cooldown must be positive, was " + cooldown);
        }
    }
}
