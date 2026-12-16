package com.bablsoft.accessflow.deploygov.internal.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Body of {@code POST /deployment-requests/{id}/verification-samples} (#1331). */
public record SubmitVerificationSampleRequest(
        @NotBlank(message = "{validation.deployment_verification_sample.step_key.required}")
        @Size(max = 128, message = "{validation.deployment_verification_sample.step_key.size}")
        @Pattern(regexp = "[A-Za-z0-9._:-]*",
                message = "{validation.deployment_verification_sample.step_key.pattern}")
        String stepKey,

        @Size(max = 64, message = "{validation.deployment_verification_sample.check_name.size}")
        String checkName,

        @NotNull(message = "{validation.deployment_verification_sample.passed.required}")
        Boolean passed,

        @Size(max = 255,
                message = "{validation.deployment_verification_sample.observed_value.size}")
        String observedValue,

        @Size(max = 4000, message = "{validation.deployment_verification_sample.detail.size}")
        String detail) {
}
