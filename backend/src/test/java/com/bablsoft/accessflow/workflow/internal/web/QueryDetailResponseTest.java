package com.bablsoft.accessflow.workflow.internal.web;

import com.bablsoft.accessflow.core.api.ResubmissionSource;
import com.bablsoft.accessflow.core.api.AiProviderType;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.QueryDetailView;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.workflow.api.QueryDecisionCause;
import com.bablsoft.accessflow.workflow.api.QueryDecisionFactor;
import com.bablsoft.accessflow.workflow.internal.QueryDecisionExplanation;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class QueryDetailResponseTest {

    @Test
    void fromCopiesAllFieldsAndNestsRefs() {
        var queryId = UUID.randomUUID();
        var dsId = UUID.randomUUID();
        var orgId = UUID.randomUUID();
        var submitterId = UUID.randomUUID();
        var aiId = UUID.randomUUID();
        var ai = new QueryDetailView.AiAnalysisDetail(
                aiId, RiskLevel.MEDIUM, 42, "summary",
                "[{\"severity\":\"HIGH\"}]", "[{\"type\":\"INDEX\"}]", true, 17L,
                AiProviderType.ANTHROPIC, "claude-sonnet-4", 100, 50,
                false, null);
        var reviewerId = UUID.randomUUID();
        var decisionId = UUID.randomUUID();
        var decision = new QueryDetailView.ReviewDecisionView(
                decisionId,
                new QueryDetailView.ReviewerRef(reviewerId, "bob@example.com", "Bob", "REVIEWER"),
                DecisionType.APPROVED,
                "lgtm",
                1,
                Instant.parse("2026-05-01T10:00:20Z"));
        var scheduledFor = Instant.parse("2026-05-02T08:00:00Z");
        var priorRunId = UUID.randomUUID();
        var view = new QueryDetailView(queryId, dsId, "Prod PG", DbType.POSTGRESQL, orgId,
                submitterId, "alice@example.com", "Alice",
                "SELECT 1", QueryType.SELECT, QueryStatus.EXECUTED,
                "ticket-42", ai, 5L, 99, null,
                priorRunId,
                null,
                "Prod plan", 24,
                List.of(decision),
                scheduledFor,
                Instant.parse("2026-05-01T10:00:00Z"),
                Instant.parse("2026-05-01T10:00:30Z"));

        var response = QueryDetailResponse.from(view);

        assertThat(response.id()).isEqualTo(queryId);
        assertThat(response.reviewDecisions()).hasSize(1);
        var decisionOut = response.reviewDecisions().get(0);
        assertThat(decisionOut.id()).isEqualTo(decisionId);
        assertThat(decisionOut.reviewer())
                .isEqualTo(new QueryDetailResponse.ReviewerRef(reviewerId, "bob@example.com", "Bob",
                        "REVIEWER"));
        assertThat(response.reviewProgress()).isNull();
        assertThat(decisionOut.decision()).isEqualTo(DecisionType.APPROVED);
        assertThat(decisionOut.comment()).isEqualTo("lgtm");
        assertThat(decisionOut.stage()).isEqualTo(1);
        assertThat(decisionOut.decidedAt()).isEqualTo(Instant.parse("2026-05-01T10:00:20Z"));
        assertThat(response.datasource()).isEqualTo(new QueryListItem.DatasourceRef(dsId, "Prod PG"));
        assertThat(response.dbType()).isEqualTo(DbType.POSTGRESQL);
        assertThat(response.submittedBy())
                .isEqualTo(new QueryListItem.SubmitterRef(submitterId, "alice@example.com", "Alice"));
        assertThat(response.sqlText()).isEqualTo("SELECT 1");
        assertThat(response.queryType()).isEqualTo(QueryType.SELECT);
        assertThat(response.status()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(response.justification()).isEqualTo("ticket-42");
        assertThat(response.rowsAffected()).isEqualTo(5L);
        assertThat(response.durationMs()).isEqualTo(99);
        assertThat(response.errorMessage()).isNull();
        assertThat(response.previousRunId()).isEqualTo(priorRunId);
        assertThat(response.reviewPlanName()).isEqualTo("Prod plan");
        assertThat(response.approvalTimeoutHours()).isEqualTo(24);
        assertThat(response.createdAt()).isEqualTo(Instant.parse("2026-05-01T10:00:00Z"));
        assertThat(response.updatedAt()).isEqualTo(Instant.parse("2026-05-01T10:00:30Z"));
        assertThat(response.scheduledFor()).isEqualTo(scheduledFor);

        var aiOut = response.aiAnalysis();
        assertThat(aiOut).isNotNull();
        assertThat(aiOut.id()).isEqualTo(aiId);
        assertThat(aiOut.riskLevel()).isEqualTo(RiskLevel.MEDIUM);
        assertThat(aiOut.riskScore()).isEqualTo(42);
        assertThat(aiOut.summary()).isEqualTo("summary");
        assertThat(aiOut.issues()).isEqualTo("[{\"severity\":\"HIGH\"}]");
        assertThat(aiOut.optimizations()).isEqualTo("[{\"type\":\"INDEX\"}]");
        assertThat(aiOut.missingIndexesDetected()).isTrue();
        assertThat(aiOut.affectsRowEstimate()).isEqualTo(17L);
        assertThat(aiOut.aiProvider()).isEqualTo(AiProviderType.ANTHROPIC);
        assertThat(aiOut.aiModel()).isEqualTo("claude-sonnet-4");
        assertThat(aiOut.promptTokens()).isEqualTo(100);
        assertThat(aiOut.completionTokens()).isEqualTo(50);
        assertThat(aiOut.failed()).isFalse();
        assertThat(aiOut.errorMessage()).isNull();
    }

    @Test
    void fromCarriesRecurrenceFields() {
        var parentId = UUID.randomUUID();
        var until = Instant.parse("2026-09-01T00:00:00Z");
        var nextRun = Instant.parse("2026-08-18T08:00:00Z");
        var view = new QueryDetailView(UUID.randomUUID(), UUID.randomUUID(), "ds",
                DbType.POSTGRESQL, UUID.randomUUID(), UUID.randomUUID(), "a@b.com", "A",
                "SELECT 1", QueryType.SELECT, QueryStatus.APPROVED,
                "weekly report", null, null, null, null, null, null, null, null,
                null, null,
                // #622 escalatedAt / escalationAfterHours
                null, null,
                List.of(),
                null,
                "0 0 8 * * MON", until, nextRun, "permission revoked", parentId,
                Instant.now(), Instant.now());

        var response = QueryDetailResponse.from(view);

        assertThat(response.recurrenceRule()).isEqualTo("0 0 8 * * MON");
        assertThat(response.recurrenceUntil()).isEqualTo(until);
        assertThat(response.recurrenceNextRunAt()).isEqualTo(nextRun);
        assertThat(response.recurrenceHaltedReason()).isEqualTo("permission revoked");
        assertThat(response.recurringParentId()).isEqualTo(parentId);
    }

    @Test
    void aiAnalysisDetailCarriesFailureFlagAndReason() {
        var ai = new QueryDetailView.AiAnalysisDetail(
                UUID.randomUUID(), RiskLevel.CRITICAL, 100,
                "AI analysis failed: provider unavailable",
                "[]", "[]", false, null,
                AiProviderType.ANTHROPIC, "unknown", 0, 0,
                true, "provider unavailable");
        var view = new QueryDetailView(UUID.randomUUID(), UUID.randomUUID(), "ds", DbType.POSTGRESQL,
                UUID.randomUUID(), UUID.randomUUID(), "a@b.com", "A",
                "SELECT 1", QueryType.SELECT, QueryStatus.PENDING_REVIEW,
                "x", ai, null, null, null, null,
                null,
                null, null,
                List.of(),
                null,
                Instant.now(), Instant.now());

        var response = QueryDetailResponse.from(view);

        assertThat(response.aiAnalysis().failed()).isTrue();
        assertThat(response.aiAnalysis().errorMessage()).isEqualTo("provider unavailable");
    }

    @Test
    void aiAnalysisDetailIsNullWhenViewHasNoAnalysis() {
        var view = new QueryDetailView(UUID.randomUUID(), UUID.randomUUID(), "ds", DbType.POSTGRESQL,
                UUID.randomUUID(), UUID.randomUUID(), "a@b.com", "A",
                "SELECT 1", QueryType.SELECT, QueryStatus.PENDING_AI,
                "x", null, null, null, null, null,
                null,
                null, null,
                List.of(),
                null,
                Instant.now(), Instant.now());

        var response = QueryDetailResponse.from(view);

        assertThat(response.aiAnalysis()).isNull();
        assertThat(response.reviewPlanName()).isNull();
        assertThat(response.approvalTimeoutHours()).isNull();
        assertThat(response.reviewDecisions()).isEmpty();
        assertThat(response.scheduledFor()).isNull();
        assertThat(response.matchedPolicy()).isNull();
    }

    @Test
    void matchedPolicyIsNullWithoutRoutingDecision() {
        var response = QueryDetailResponse.from(minimalView());

        assertThat(response.matchedPolicy()).isNull();
    }

    @Test
    void matchedPolicyIsPopulatedFromRoutingDecision() {
        var policyId = UUID.randomUUID();
        var matched = new com.bablsoft.accessflow.workflow.internal.routing.MatchedRoutingPolicyView(
                policyId, "Block payroll deletes",
                com.bablsoft.accessflow.workflow.api.RoutingAction.AUTO_REJECT, "payroll protected");

        var response = QueryDetailResponse.from(minimalView(), matched);

        assertThat(response.matchedPolicy()).isNotNull();
        assertThat(response.matchedPolicy().policyId()).isEqualTo(policyId);
        assertThat(response.matchedPolicy().policyName()).isEqualTo("Block payroll deletes");
        assertThat(response.matchedPolicy().action())
                .isEqualTo(com.bablsoft.accessflow.workflow.api.RoutingAction.AUTO_REJECT);
        assertThat(response.matchedPolicy().reason()).isEqualTo("payroll protected");
    }

    @Test
    void aHookDecisionIsSurfacedWithItsSourceAndResult() {
        var hookId = UUID.randomUUID();
        var matched = new com.bablsoft.accessflow.workflow.internal.routing.MatchedRoutingPolicyView(
                null, null, com.bablsoft.accessflow.workflow.api.RoutingAction.ESCALATE, "pii",
                com.bablsoft.accessflow.workflow.api.RoutingDecisionSource.DECISION_HOOK, hookId);
        var result = new com.bablsoft.accessflow.workflow.internal.hook.DecisionHookResultView(hookId,
                "OPA", com.bablsoft.accessflow.workflow.api.DecisionHookOutcome.ESCALATE, null, 1,
                "pii", 200, 14L, java.time.Instant.parse("2026-09-28T10:00:00Z"));

        var response = QueryDetailResponse.from(minimalView(), matched, null, List.of(), false,
                List.of(), null, result);

        assertThat(response.matchedPolicy().source())
                .isEqualTo(com.bablsoft.accessflow.workflow.api.RoutingDecisionSource.DECISION_HOOK);
        assertThat(response.matchedPolicy().decisionHookId()).isEqualTo(hookId);
        assertThat(response.decisionHook().decisionHookName()).isEqualTo("OPA");
        assertThat(response.decisionHook().outcome())
                .isEqualTo(com.bablsoft.accessflow.workflow.api.DecisionHookOutcome.ESCALATE);
        assertThat(response.decisionHook().latencyMs()).isEqualTo(14L);
    }

    @Test
    void aPolicyDecisionDefaultsToThePolicySourceAndNoHook() {
        var matched = new com.bablsoft.accessflow.workflow.internal.routing.MatchedRoutingPolicyView(
                UUID.randomUUID(), "P", com.bablsoft.accessflow.workflow.api.RoutingAction.ESCALATE,
                "r");

        var response = QueryDetailResponse.from(minimalView(), matched);

        assertThat(response.matchedPolicy().source())
                .isEqualTo(com.bablsoft.accessflow.workflow.api.RoutingDecisionSource.POLICY);
        assertThat(response.decisionHook()).isNull();
    }

    @Test
    void sqlReviewFindingsAreEmptyUnlessSupplied() {
        assertThat(QueryDetailResponse.from(minimalView()).sqlReviewFindings()).isEmpty();
        assertThat(QueryDetailResponse.from(minimalView(), null, null, null, false)
                .sqlReviewFindings()).isEmpty();
        assertThat(QueryDetailResponse.from(minimalView(), null, null, null, false, null)
                .sqlReviewFindings()).isEmpty();
    }

    @Test
    void sqlReviewFindingsAreCopiedOntoTheResponse() {
        var finding = new SqlReviewFindingDetail("select_star",
                com.bablsoft.accessflow.sqlreview.api.SqlReviewSeverity.BLOCK, 0, 1,
                "Avoid SELECT *");

        var response = QueryDetailResponse.from(minimalView(), null, null, null, false,
                List.of(finding));

        assertThat(response.sqlReviewFindings()).containsExactly(finding);
    }

    @Test
    void effectiveSqlIsNullUnlessSuppliedAndCopiedWhenPresent() {
        assertThat(QueryDetailResponse.from(minimalView()).effectiveSql()).isNull();
        assertThat(QueryDetailResponse.from(minimalView(), null, null, null, false, null)
                .effectiveSql()).isNull();

        var response = QueryDetailResponse.from(minimalView(), null, null, null, false, null,
                "SELECT * FROM (SELECT * FROM t WHERE region = ?) t");

        assertThat(response.effectiveSql())
                .isEqualTo("SELECT * FROM (SELECT * FROM t WHERE region = ?) t");
    }

    @Test
    void callingApplicationIsCopiedOntoTheResponse() {
        var m = minimalView();
        assertThat(QueryDetailResponse.from(m).applicationName()).isNull();

        var view = new QueryDetailView(m.id(), m.datasourceId(), m.datasourceName(), m.dbType(),
                m.organizationId(), m.submittedByUserId(), m.submittedByEmail(),
                m.submittedByDisplayName(), m.sqlText(), m.queryType(), m.status(), m.justification(),
                null, null, null, null, null, null, null, null, null, null, null, null, List.of(),
                null, null, null, null, null, null, m.createdAt(), m.updatedAt(), null, null,
                "reporting", com.bablsoft.accessflow.core.api.ApplicationNameSource.HEADER);

        var response = QueryDetailResponse.from(view);

        assertThat(response.applicationName()).isEqualTo("reporting");
        assertThat(response.applicationNameSource())
                .isEqualTo(com.bablsoft.accessflow.core.api.ApplicationNameSource.HEADER);
    }

    @Test
    void linkedTicketsAreEmptyForThreeArgOverloadAndNullList() {
        assertThat(QueryDetailResponse.from(minimalView()).linkedTickets()).isEmpty();
        assertThat(QueryDetailResponse.from(minimalView(), null).linkedTickets()).isEmpty();
        assertThat(QueryDetailResponse.from(minimalView(), null, null).linkedTickets()).isEmpty();
        assertThat(QueryDetailResponse.from(minimalView(), null, null, null).linkedTickets())
                .isEmpty();
    }

    @Test
    void linkedTicketsAreMappedFromQueryTicketViews() {
        var ticketId = UUID.randomUUID();
        var createdAt = Instant.parse("2026-07-01T09:00:00Z");
        var updatedAt = Instant.parse("2026-07-01T10:00:00Z");
        var ticket = new com.bablsoft.accessflow.core.api.QueryTicketView(
                ticketId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "SERVICENOW", "QUERY_REJECTED", "sys-id-1", "INC0010023",
                "https://sn.example/incident/1", "Resolved", "Fixed", createdAt, updatedAt);

        var response = QueryDetailResponse.from(minimalView(), null, null, List.of(ticket));

        assertThat(response.linkedTickets()).hasSize(1);
        var out = response.linkedTickets().get(0);
        assertThat(out.id()).isEqualTo(ticketId);
        assertThat(out.system()).isEqualTo("SERVICENOW");
        assertThat(out.triggerEvent()).isEqualTo("QUERY_REJECTED");
        assertThat(out.externalKey()).isEqualTo("INC0010023");
        assertThat(out.url()).isEqualTo("https://sn.example/incident/1");
        assertThat(out.status()).isEqualTo("Resolved");
        assertThat(out.resolution()).isEqualTo("Fixed");
        assertThat(out.createdAt()).isEqualTo(createdAt);
        assertThat(out.updatedAt()).isEqualTo(updatedAt);
    }

    @Test
    void approvedByGrantIsNullWithoutGrantProvenance() {
        var response = QueryDetailResponse.from(minimalView());

        assertThat(response.approvedByGrant()).isNull();
    }

    @Test
    void approvedByGrantIsPopulatedFromGrantView() {
        var grantId = UUID.randomUUID();
        var approverId = UUID.randomUUID();
        var approvedAt = Instant.parse("2026-07-01T09:00:00Z");
        var expiresAt = Instant.parse("2026-07-01T13:00:00Z");
        var grant = new com.bablsoft.accessflow.access.api.AccessGrantView(
                grantId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                true, false, false, List.of("public"), null,
                com.bablsoft.accessflow.access.api.AccessGrantStatus.APPROVED, expiresAt,
                approverId, "approver@x.io", approvedAt);

        var response = QueryDetailResponse.from(minimalView(grantId), null, grant);

        assertThat(response.approvedByGrant()).isNotNull();
        assertThat(response.approvedByGrant().grantId()).isEqualTo(grantId);
        assertThat(response.approvedByGrant().approverId()).isEqualTo(approverId);
        assertThat(response.approvedByGrant().approverEmail()).isEqualTo("approver@x.io");
        assertThat(response.approvedByGrant().approvedAt()).isEqualTo(approvedAt);
        assertThat(response.approvedByGrant().expiresAt()).isEqualTo(expiresAt);
    }

    @Test
    void approvedByGrantKeepsGrantIdWhenGrantRowUnresolvable() {
        var grantId = UUID.randomUUID();

        var response = QueryDetailResponse.from(minimalView(grantId), null, null);

        assertThat(response.approvedByGrant()).isNotNull();
        assertThat(response.approvedByGrant().grantId()).isEqualTo(grantId);
        assertThat(response.approvedByGrant().approverEmail()).isNull();
        assertThat(response.approvedByGrant().approvedAt()).isNull();
    }

    private QueryDetailView minimalView() {
        return minimalView(null);
    }

    private QueryDetailView minimalView(UUID approvedByGrantId) {
        return new QueryDetailView(UUID.randomUUID(), UUID.randomUUID(), "ds", DbType.POSTGRESQL,
                UUID.randomUUID(), UUID.randomUUID(), "a@b.com", "A",
                "SELECT 1", QueryType.SELECT, QueryStatus.REJECTED,
                "x", null, null, null, null, null,
                approvedByGrantId,
                null, null,
                List.of(),
                null,
                Instant.now(), Instant.now());
    }

    @Test
    void aiAnalysisDetailFallsBackToEmptyArrayWhenIssuesJsonIsNull() {
        var ai = new QueryDetailView.AiAnalysisDetail(
                UUID.randomUUID(), RiskLevel.LOW, 5, "ok",
                null, null, false, null,
                AiProviderType.OPENAI, "gpt-4o", 0, 0,
                false, null);
        var view = new QueryDetailView(UUID.randomUUID(), UUID.randomUUID(), "ds", DbType.POSTGRESQL,
                UUID.randomUUID(), UUID.randomUUID(), "a@b.com", "A",
                "SELECT 1", QueryType.SELECT, QueryStatus.PENDING_REVIEW,
                "x", ai, null, null, null, null,
                null,
                null, null,
                List.of(),
                null,
                Instant.now(), Instant.now());

        var response = QueryDetailResponse.from(view);

        assertThat(response.aiAnalysis().issues()).isEqualTo("[]");
        assertThat(response.aiAnalysis().optimizations()).isEqualTo("[]");
    }

    /** The AF-645 prediction is access-controlled, so only the explicit 5-arg form serves it. */
    private static QueryDetailResponse withPredictionVisible(QueryDetailView view) {
        return QueryDetailResponse.from(view, null, null, List.of(), true);
    }

    @Test
    void approvalPredictionIsNullWhenNoPredictionRowExistsYet() {
        var response = withPredictionVisible(minimalView());

        assertThat(response.approvalPrediction()).isNull();
    }

    @Test
    void approvalPredictionCopiesTheScoredProbability() {
        var predictionId = UUID.randomUUID();
        var createdAt = Instant.parse("2026-08-01T09:00:00Z");

        var response = withPredictionVisible(viewWithPrediction(
                new QueryDetailView.ApprovalPredictionDetail(predictionId, 0.78, false, null,
                        false, createdAt)));

        assertThat(response.approvalPrediction()).isEqualTo(
                new QueryDetailResponse.ApprovalPredictionDetail(predictionId, 0.78, false, null,
                        false, createdAt));
    }

    @Test
    void approvalPredictionCarriesTheSkippedTokenWithoutAProbability() {
        var response = withPredictionVisible(viewWithPrediction(
                new QueryDetailView.ApprovalPredictionDetail(UUID.randomUUID(), null, true,
                        "MODEL_NOT_SERVING", false, Instant.parse("2026-08-01T09:00:00Z"))));

        assertThat(response.approvalPrediction().probability()).isNull();
        assertThat(response.approvalPrediction().skipped()).isTrue();
        assertThat(response.approvalPrediction().skippedReason()).isEqualTo("MODEL_NOT_SERVING");
        assertThat(response.approvalPrediction().failed()).isFalse();
    }

    @Test
    void approvalPredictionCarriesTheFailedSentinel() {
        var response = withPredictionVisible(viewWithPrediction(
                new QueryDetailView.ApprovalPredictionDetail(UUID.randomUUID(), null, false, null,
                        true, Instant.parse("2026-08-01T09:00:00Z"))));

        assertThat(response.approvalPrediction().probability()).isNull();
        assertThat(response.approvalPrediction().skipped()).isFalse();
        assertThat(response.approvalPrediction().failed()).isTrue();
    }

    /**
     * AF-645: the controller passes {@code false} for the submitter, so the block is dropped rather
     * than merely hidden client-side. Every other field must survive the drop.
     */
    @Test
    void approvalPredictionIsDroppedWhenTheCallerMayNotSeeIt() {
        var view = viewWithPrediction(new QueryDetailView.ApprovalPredictionDetail(
                UUID.randomUUID(), 0.78, false, null, false,
                Instant.parse("2026-08-01T09:00:00Z")));

        var response = QueryDetailResponse.from(view, null, null, List.of(), false);

        assertThat(response.approvalPrediction()).isNull();
        assertThat(response.id()).isEqualTo(view.id());
        assertThat(response.sqlText()).isEqualTo(view.sqlText());
    }

    /**
     * The shorter arities must fail <em>closed</em>: a future mapper that forgets the flag should
     * omit an access-controlled field, never leak it.
     */
    @Test
    void theConvenienceOverloadsOmitTheApprovalPredictionByDefault() {
        var view = viewWithPrediction(new QueryDetailView.ApprovalPredictionDetail(
                UUID.randomUUID(), 0.78, false, null, false,
                Instant.parse("2026-08-01T09:00:00Z")));

        assertThat(QueryDetailResponse.from(view).approvalPrediction()).isNull();
        assertThat(QueryDetailResponse.from(view, null).approvalPrediction()).isNull();
        assertThat(QueryDetailResponse.from(view, null, null).approvalPrediction()).isNull();
        assertThat(QueryDetailResponse.from(view, null, null, List.of()).approvalPrediction())
                .isNull();
    }

    private QueryDetailView viewWithPrediction(
            QueryDetailView.ApprovalPredictionDetail prediction) {
        return new QueryDetailView(UUID.randomUUID(), UUID.randomUUID(), "ds", DbType.POSTGRESQL,
                UUID.randomUUID(), UUID.randomUUID(), "a@b.com", "A",
                "SELECT 1", QueryType.SELECT, QueryStatus.PENDING_REVIEW,
                "x", null, null, prediction, null, null, null,
                null,
                null,
                null, null,
                List.of(),
                null,
                Instant.now(), Instant.now());
    }

    @Test
    void fromCarriesTheBytesScannedCapAndTheBytesEstimate() {
        var estimate = new QueryDetailView.CostEstimateDetail(UUID.randomUUID(), "bigquery",
                QueryType.SELECT, true, null, null, null, null, null, null, null, false, null, 4,
                7_000L);
        var base = new QueryDetailView(UUID.randomUUID(), UUID.randomUUID(), "Wh", DbType.BIGQUERY,
                UUID.randomUUID(), UUID.randomUUID(), "a@x.io", "A", "SELECT 1", QueryType.SELECT,
                QueryStatus.REJECTED, null, null, estimate, null, null, null, null, null, null,
                null, null, null, null, List.of(), null, null, null, null, null, null,
                Instant.now(), Instant.now(), null, null, null, null,
                new QueryDetailView.BytesScannedCapDetail(1_000L,
                        com.bablsoft.accessflow.core.api.BytesScannedCapSource.GRANT,
                        com.bablsoft.accessflow.core.api.BytesScannedCapOutcome.EXCEEDED));

        var response = QueryDetailResponse.from(base);

        assertThat(response.costEstimate().estimatedBytesScanned()).isEqualTo(7_000L);
        assertThat(response.bytesScannedCap()).isEqualTo(new QueryDetailResponse.BytesScannedCapDetail(
                1_000L, com.bablsoft.accessflow.core.api.BytesScannedCapSource.GRANT,
                com.bablsoft.accessflow.core.api.BytesScannedCapOutcome.EXCEEDED));
    }

    @Test
    void theCompatibleCostEstimateConstructorLeavesTheBytesEstimateAbsent() {
        var estimate = new QueryDetailView.CostEstimateDetail(UUID.randomUUID(), "postgresql",
                QueryType.SELECT, true, 1L, null, null, null, null, null, null, false, null, 4);

        assertThat(estimate.estimatedBytesScanned()).isNull();
    }

    @Test
    void fromMapsReviewProgress() {
        var userId = UUID.randomUUID();
        var now = Instant.parse("2026-05-01T10:00:00Z");
        var view = new QueryDetailView(UUID.randomUUID(), UUID.randomUUID(), "Prod PG",
                DbType.POSTGRESQL, UUID.randomUUID(), UUID.randomUUID(), "alice@example.com",
                "Alice", "SELECT 1", QueryType.SELECT, QueryStatus.PENDING_REVIEW, null, null,
                null, null, null, null, null, "Prod plan", 24, List.of(), null, now, now);
        var progress = new com.bablsoft.accessflow.workflow.internal.ReviewProgress(1, 2, List.of(
                new com.bablsoft.accessflow.workflow.internal.ReviewProgress.StageProgress(1, 1,
                        com.bablsoft.accessflow.workflow.internal.ReviewProgress.StageState.CURRENT,
                        List.of(
                                new com.bablsoft.accessflow.workflow.internal.ReviewProgress
                                        .PendingApprover(new QueryDetailView.ReviewerRef(userId,
                                        "bob@example.com", "Bob", "ADMIN"), null),
                                new com.bablsoft.accessflow.workflow.internal.ReviewProgress
                                        .PendingApprover(null, "REVIEWER")))));

        var response = QueryDetailResponse.from(view, null, null, List.of(), false, List.of(),
                null, null, progress);

        var out = response.reviewProgress();
        assertThat(out.currentStage()).isEqualTo(1);
        assertThat(out.requiredApprovals()).isEqualTo(2);
        var stage = out.stages().get(0);
        assertThat(stage.stage()).isEqualTo(1);
        assertThat(stage.approvalsGranted()).isEqualTo(1);
        assertThat(stage.state()).isEqualTo(
                com.bablsoft.accessflow.workflow.internal.ReviewProgress.StageState.CURRENT);
        assertThat(stage.pendingApprovers()).containsExactly(
                new QueryDetailResponse.ReviewProgressDetail.PendingApproverDetail(
                        new QueryDetailResponse.ReviewerRef(userId, "bob@example.com", "Bob",
                                "ADMIN"), null),
                new QueryDetailResponse.ReviewProgressDetail.PendingApproverDetail(null,
                        "REVIEWER"));
    }

    @Test
    void mapsTheDecisionExplanation() {
        var response = QueryDetailResponse.from(minimalView(), null, null, List.of(), false,
                List.of(), null, null, null, new QueryDecisionExplanation(
                        QueryDecisionCause.REVIEW_PLAN_REQUIRES_REVIEW,
                        List.of(QueryDecisionFactor.NO_REVIEW_PLAN)), null);

        assertThat(response.decisionExplanation()).isEqualTo(
                new QueryDetailResponse.DecisionExplanationDetail(
                        QueryDecisionCause.REVIEW_PLAN_REQUIRES_REVIEW,
                        List.of(QueryDecisionFactor.NO_REVIEW_PLAN)));
    }

    @Test
    void anUnrecordedDecisionExplanationIsNull() {
        assertThat(QueryDetailResponse.from(minimalView()).decisionExplanation()).isNull();
    }

    @Test
    void fromLinksAResubmissionBothWays() {
        var original = new ResubmissionSource(UUID.randomUUID(), QueryStatus.REJECTED);
        var newer = UUID.randomUUID();

        var linked = QueryDetailResponse.from(resubmittedView(original, newer));
        var plain = QueryDetailResponse.from(resubmittedView(null, null));

        assertThat(linked.resubmissionOf())
                .isEqualTo(new QueryDetailResponse.ResubmissionOf(original.id(), QueryStatus.REJECTED));
        assertThat(linked.resubmittedAsId()).isEqualTo(newer);
        assertThat(plain.resubmissionOf()).isNull();
        assertThat(plain.resubmittedAsId()).isNull();
    }

    private static QueryDetailView resubmittedView(ResubmissionSource original, UUID newer) {
        return new QueryDetailView(UUID.randomUUID(), UUID.randomUUID(), "ds", DbType.POSTGRESQL,
                UUID.randomUUID(), UUID.randomUUID(), "a@b.com", "A", "SELECT 1", QueryType.SELECT,
                QueryStatus.REJECTED, null, null, null, null, null, null, null, null, null, null, null, null,
                null, List.of(), null, null, null, null, null, null, Instant.now(), Instant.now(), null, null,
                null, null, null, null, original, newer);
    }
}
