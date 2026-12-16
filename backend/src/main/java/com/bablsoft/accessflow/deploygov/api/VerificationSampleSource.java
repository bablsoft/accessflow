package com.bablsoft.accessflow.deploygov.api;

/**
 * Who took a verification sample (#1331), mirroring the {@code verification_sample_source} PG
 * enum: the scheduled job evaluating a configured check, or the pipeline pushing one of its own.
 */
public enum VerificationSampleSource {
    JOB,
    PIPELINE
}
