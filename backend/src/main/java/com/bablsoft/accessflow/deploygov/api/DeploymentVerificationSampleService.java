package com.bablsoft.accessflow.deploygov.api;

/**
 * Pipeline-pushed verification samples (#1331): canary steps and smoke tests the pipeline reports
 * while a post-deployment verification window is open. Idempotent on the step key. Failed pushed
 * samples count together toward the {@code pipeline} pseudo-check and fail the verification as
 * soon as they reach its threshold; a pass never ends the window early.
 */
public interface DeploymentVerificationSampleService {

    /** Default {@code check_name} of a pushed sample, and the name of the pseudo-check. */
    String PIPELINE_CHECK = "pipeline";

    /** The most pushed samples one deployment request may hold. */
    int MAX_PUSHED_SAMPLES = 500;

    /**
     * Record one pushed sample.
     *
     * @throws DeploymentRequestNotFoundException            unknown or cross-org id
     * @throws DeploymentRequestPermissionException          the caller is neither the submitter, a
     *                                                       {@code can_trigger} holder, nor an admin
     * @throws DeploymentVerificationNotRunningException     no verification window is open
     * @throws DeploymentVerificationSampleConflictException the step key was already reported
     *                                                       with the other result
     * @throws DeploymentVerificationSampleLimitException    the request already holds
     *                                                       {@link #MAX_PUSHED_SAMPLES} pushed samples
     */
    SubmitResult submit(SubmitVerificationSampleCommand command);

    /**
     * @param created            false when the step key had already been reported (a replay)
     * @param verificationStatus the request's verification status after this call
     */
    record SubmitResult(DeploymentVerificationSampleView sample, boolean created,
                        VerificationStatus verificationStatus) {
    }
}
