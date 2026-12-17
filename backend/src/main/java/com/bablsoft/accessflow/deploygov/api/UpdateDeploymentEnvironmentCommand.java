package com.bablsoft.accessflow.deploygov.api;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Update a deployment environment. Null fields are left unchanged. {@code clearRequiredApprovals}
 * / {@code clearReviewPlan} / {@code clearDatasource} / {@code clearVerification} unset the
 * nullable fields and win over a value supplied in the same command. {@code tags} replaces the
 * whole tag list — an explicit empty list clears it, so no {@code clearTags} flag exists. A
 * {@code sortOrder} already held by another environment of the pipeline is rejected (#877).
 * {@code verificationCredentials} (#1333) maps a check name to its credential change, resolved
 * against the stored check of that name; a check absent from the map keeps its credential.
 */
public record UpdateDeploymentEnvironmentCommand(
        String name,
        Integer sortOrder,
        Boolean requireReview,
        Integer requiredApprovals,
        Boolean clearRequiredApprovals,
        UUID reviewPlanId,
        Boolean clearReviewPlan,
        Boolean allowBreakGlass,
        List<String> tags,
        UUID datasourceId,
        Boolean clearDatasource,
        Boolean changeTicketRequired,
        DeploymentVerificationConfig verification,
        Boolean clearVerification,
        Map<String, VerificationCredentialChange> verificationCredentials) {

    public UpdateDeploymentEnvironmentCommand {
        verificationCredentials = verificationCredentials == null ? Map.of()
                : Map.copyOf(verificationCredentials);
    }

    public UpdateDeploymentEnvironmentCommand(String name, Integer sortOrder, Boolean requireReview,
                                              Integer requiredApprovals,
                                              Boolean clearRequiredApprovals, UUID reviewPlanId,
                                              Boolean clearReviewPlan, Boolean allowBreakGlass,
                                              List<String> tags, UUID datasourceId,
                                              Boolean clearDatasource, Boolean changeTicketRequired,
                                              DeploymentVerificationConfig verification,
                                              Boolean clearVerification) {
        this(name, sortOrder, requireReview, requiredApprovals, clearRequiredApprovals, reviewPlanId,
                clearReviewPlan, allowBreakGlass, tags, datasourceId, clearDatasource,
                changeTicketRequired, verification, clearVerification, null);
    }
}
