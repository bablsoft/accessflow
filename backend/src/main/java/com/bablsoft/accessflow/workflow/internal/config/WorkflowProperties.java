package com.bablsoft.accessflow.workflow.internal.config;

import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

@ConfigurationProperties("accessflow.workflow")
@Validated
public record WorkflowProperties(@NotNull Duration timeoutPollInterval,
                                 @NotNull Duration scheduledRunPollInterval,
                                 @NotNull Duration recurringRunPollInterval,
                                 @NotNull Duration recurrenceMinInterval,
                                 @NotNull Duration escalationPollInterval,
                                 @NotNull Duration executionLockTtl,
                                 @NotNull Duration strandedExecutionPollInterval,
                                 @NotNull Duration defaultApprovalTimeout) {

    public WorkflowProperties {
        if (timeoutPollInterval == null) {
            timeoutPollInterval = Duration.ofMinutes(5);
        }
        if (scheduledRunPollInterval == null) {
            scheduledRunPollInterval = Duration.ofMinutes(1);
        }
        if (recurringRunPollInterval == null) {
            recurringRunPollInterval = Duration.ofMinutes(1);
        }
        if (recurrenceMinInterval == null) {
            recurrenceMinInterval = Duration.ofMinutes(5);
        }
        if (escalationPollInterval == null) {
            escalationPollInterval = Duration.ofMinutes(5);
        }
        if (executionLockTtl == null) {
            executionLockTtl = Duration.ofHours(1);
        }
        if (strandedExecutionPollInterval == null) {
            strandedExecutionPollInterval = Duration.ofMinutes(1);
        }
        if (defaultApprovalTimeout == null) {
            defaultApprovalTimeout = Duration.ofHours(24);
        }
        if (defaultApprovalTimeout.isNegative() || defaultApprovalTimeout.isZero()) {
            throw new IllegalArgumentException(
                    "accessflow.workflow.default-approval-timeout must be positive");
        }
    }
}
