package com.bablsoft.accessflow.deploygov.api;

import com.bablsoft.accessflow.core.api.Permission;

import java.util.Set;
import java.util.UUID;

/** One pipeline-pushed verification sample (#1331). {@code checkName} may be null. */
public record SubmitVerificationSampleCommand(
        UUID deploymentRequestId,
        UUID organizationId,
        UUID callerId,
        Set<Permission> callerPermissions,
        String stepKey,
        String checkName,
        boolean passed,
        String observedValue,
        String detail,
        String ipAddress) {
}
