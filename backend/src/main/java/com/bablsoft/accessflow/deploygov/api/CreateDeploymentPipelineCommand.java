package com.bablsoft.accessflow.deploygov.api;

import java.util.UUID;

/**
 * Create a deployment pipeline. {@code aiAnalysisEnabled} defaults to {@code true} when null;
 * {@code reviewPlanId} and {@code aiConfigId} must each belong to the organization.
 */
public record CreateDeploymentPipelineCommand(
        UUID organizationId,
        String name,
        PipelineProvider provider,
        String repositoryUrl,
        String projectRef,
        UUID reviewPlanId,
        Boolean aiAnalysisEnabled,
        UUID aiConfigId) {
}
