package com.bablsoft.accessflow.deploygov.api;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Create a deployment environment. {@code sortOrder} is the environment's position in the
 * pipeline's promotion ladder — unique per pipeline; null appends after the current last one
 * (#877). {@code requireReview} defaults to {@code true} and {@code allowBreakGlass} to
 * {@code false} when null; {@code requiredApprovals} and {@code reviewPlanId} are nullable
 * per-environment overrides of the pipeline's plan. {@code tags} are free-form labels (null or
 * empty = no tags); the service trims, drops blanks and de-duplicates. {@code datasourceId}
 * optionally names the datasource the environment's schema changes land on — it must belong to
 * the pipeline's organization; null = deploy-only. {@code changeTicketRequired} defaults to
 * {@code false} when null (#990). {@code verification} is the optional post-deployment
 * verification config; null = off (#1023). {@code verificationCredentials} (#1333) carries each
 * check's credential keyed by check name — on create only a {@code Replace} can set one.
 */
public record CreateDeploymentEnvironmentCommand(
        String name,
        Integer sortOrder,
        Boolean requireReview,
        Integer requiredApprovals,
        UUID reviewPlanId,
        Boolean allowBreakGlass,
        List<String> tags,
        UUID datasourceId,
        Boolean changeTicketRequired,
        DeploymentVerificationConfig verification,
        Map<String, VerificationCredentialChange> verificationCredentials) {

    public CreateDeploymentEnvironmentCommand {
        verificationCredentials = verificationCredentials == null ? Map.of()
                : Map.copyOf(verificationCredentials);
    }

    public CreateDeploymentEnvironmentCommand(String name, Integer sortOrder, Boolean requireReview,
                                              Integer requiredApprovals, UUID reviewPlanId,
                                              Boolean allowBreakGlass, List<String> tags,
                                              UUID datasourceId, Boolean changeTicketRequired,
                                              DeploymentVerificationConfig verification) {
        this(name, sortOrder, requireReview, requiredApprovals, reviewPlanId, allowBreakGlass, tags,
                datasourceId, changeTicketRequired, verification, null);
    }
}
