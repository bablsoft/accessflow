package com.bablsoft.accessflow.deploygov.api;

import java.time.Duration;
import java.util.List;

/**
 * An environment's post-deployment verification config (#1023): sample every
 * {@code sampleInterval} for {@code window}, failing once a check has failed
 * {@code failureThreshold} samples. {@code pipelineFailureThreshold} (#1331, nullable) is the
 * threshold of the {@code pipeline} pseudo-check that pipeline-pushed samples count toward.
 */
public record DeploymentVerificationConfig(Duration window, Duration sampleInterval,
                                           int failureThreshold, Integer pipelineFailureThreshold,
                                           List<VerificationCheck> checks) {

    public DeploymentVerificationConfig {
        checks = checks == null ? List.of() : List.copyOf(checks);
    }

    public DeploymentVerificationConfig(Duration window, Duration sampleInterval,
                                        int failureThreshold, List<VerificationCheck> checks) {
        this(window, sampleInterval, failureThreshold, null, checks);
    }

    /** The pushed-sample threshold: its own when set, else {@code failureThreshold}. */
    public int effectivePipelineFailureThreshold() {
        return pipelineFailureThreshold == null ? failureThreshold : pipelineFailureThreshold;
    }
}
