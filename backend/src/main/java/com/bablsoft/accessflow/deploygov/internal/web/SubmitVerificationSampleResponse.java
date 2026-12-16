package com.bablsoft.accessflow.deploygov.internal.web;

import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationSampleService.SubmitResult;
import com.bablsoft.accessflow.deploygov.api.VerificationStatus;

/**
 * Answer to a pushed verification sample (#1331): the stored sample and the request's verification
 * status after it — {@code FAILED} when this sample reached the pipeline threshold.
 */
public record SubmitVerificationSampleResponse(DeploymentVerificationSampleResponse sample,
                                               VerificationStatus verificationStatus) {

    static SubmitVerificationSampleResponse from(SubmitResult result) {
        return new SubmitVerificationSampleResponse(
                DeploymentVerificationSampleResponse.from(result.sample()),
                result.verificationStatus());
    }
}
