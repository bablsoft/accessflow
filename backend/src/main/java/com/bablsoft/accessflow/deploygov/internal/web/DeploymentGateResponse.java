package com.bablsoft.accessflow.deploygov.internal.web;

import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.deploygov.api.DeploymentGateView;
import com.bablsoft.accessflow.deploygov.api.VerificationStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The gate's wire shape (#693) — see docs/04-api-spec.md → "Deployment gate & outcome reporting". */
public record DeploymentGateResponse(
        UUID requestId,
        QueryStatus status,
        boolean releasable,
        Approvals approvals,
        List<DeploymentReviewDecisionResponse> decisions,
        boolean frozen,
        String freezeReason,
        Instant scheduledFor,
        RiskLevel aiRiskLevel,
        boolean changeTicketRequired,
        DeploymentChangeTicketResponse changeTicket,
        /** Post-deployment verification state (#1025); never feeds {@code releasable}. */
        VerificationStatus verificationStatus,
        String verificationDetail,
        /** Every linked query request APPROVED or EXECUTED (#1032) — one of the gate's conjuncts. */
        boolean linkedQueriesReady,
        List<DeploymentLinkedQueryResponse> linkedQueries) {

    record Approvals(int required, int granted) {
    }

    static DeploymentGateResponse from(DeploymentGateView view) {
        return new DeploymentGateResponse(view.requestId(), view.status(), view.releasable(),
                new Approvals(view.requiredApprovals(), view.grantedApprovals()),
                view.decisions().stream().map(DeploymentReviewDecisionResponse::from).toList(),
                view.frozen(), view.freezeReason(), view.scheduledFor(), view.aiRiskLevel(),
                view.changeTicketRequired(), DeploymentChangeTicketResponse.from(view.changeTicket()),
                view.verificationStatus(), view.verificationDetail(), view.linkedQueriesReady(),
                view.linkedQueries().stream().map(DeploymentLinkedQueryResponse::from).toList());
    }
}
