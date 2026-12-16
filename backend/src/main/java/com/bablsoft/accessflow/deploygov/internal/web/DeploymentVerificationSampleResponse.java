package com.bablsoft.accessflow.deploygov.internal.web;

import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationSampleView;
import com.bablsoft.accessflow.deploygov.api.VerificationCheckKind;
import com.bablsoft.accessflow.deploygov.api.VerificationSampleSource;

import java.time.Instant;
import java.util.UUID;

/**
 * One post-deployment verification sample on the wire (#1025). A pipeline-pushed sample (#1331)
 * has no {@code checkKind} and carries its {@code stepKey}.
 */
public record DeploymentVerificationSampleResponse(
        UUID id,
        UUID deploymentRequestId,
        String checkName,
        VerificationCheckKind checkKind,
        Instant sampledAt,
        boolean passed,
        String observedValue,
        String detail,
        VerificationSampleSource source,
        String stepKey) {

    static DeploymentVerificationSampleResponse from(DeploymentVerificationSampleView view) {
        return new DeploymentVerificationSampleResponse(view.id(), view.deploymentRequestId(),
                view.checkName(), view.checkKind(), view.sampledAt(), view.passed(),
                view.observedValue(), view.detail(), view.source(), view.stepKey());
    }
}
