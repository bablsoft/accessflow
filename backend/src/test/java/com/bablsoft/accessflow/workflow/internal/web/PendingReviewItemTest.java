package com.bablsoft.accessflow.workflow.internal.web;

import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.workflow.api.ReviewService.ApproverRef;
import com.bablsoft.accessflow.workflow.api.ReviewService.PendingReview;
import com.bablsoft.accessflow.workflow.api.ReviewService.ReviewProgressSummary;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class PendingReviewItemTest {

    @Test
    void fromMapsAllFieldsWhenAiAnalysisPresent() {
        var queryId = UUID.randomUUID();
        var datasourceId = UUID.randomUUID();
        var submitterId = UUID.randomUUID();
        var aiAnalysisId = UUID.randomUUID();
        var createdAt = Instant.parse("2025-01-15T10:00:00Z");
        var pending = new PendingReview(
                queryId, datasourceId, "Production",
                submitterId, "alice@example.com",
                "SELECT 1", QueryType.SELECT, "ticket-42",
                aiAnalysisId, RiskLevel.MEDIUM, 42, "Single-row UPDATE",
                0.78, 1, createdAt);

        var item = PendingReviewItem.from(pending);

        assertThat(item.id()).isEqualTo(queryId);
        assertThat(item.datasource())
                .isEqualTo(new PendingReviewItem.DatasourceSummary(datasourceId, "Production"));
        assertThat(item.submittedBy())
                .isEqualTo(new PendingReviewItem.SubmitterSummary(submitterId,
                        "alice@example.com"));
        assertThat(item.sqlText()).isEqualTo("SELECT 1");
        assertThat(item.queryType()).isEqualTo(QueryType.SELECT);
        assertThat(item.justification()).isEqualTo("ticket-42");
        assertThat(item.aiAnalysis()).isEqualTo(new PendingReviewItem.AiAnalysisSummary(
                aiAnalysisId, RiskLevel.MEDIUM, 42, "Single-row UPDATE"));
        assertThat(item.approvalProbability()).isEqualTo(0.78);
        assertThat(item.currentStage()).isEqualTo(1);
        assertThat(item.createdAt()).isEqualTo(createdAt);
    }

    @Test
    void fromOmitsAiAnalysisWhenAnalysisIdIsNull() {
        var pending = new PendingReview(
                UUID.randomUUID(), UUID.randomUUID(), "Staging",
                UUID.randomUUID(), "bob@example.com",
                "INSERT INTO t VALUES (1)", QueryType.INSERT, null,
                null, null, null, null,
                null, 2, Instant.parse("2025-01-15T10:00:00Z"));

        var item = PendingReviewItem.from(pending);

        assertThat(item.aiAnalysis()).isNull();
        assertThat(item.justification()).isNull();
        assertThat(item.currentStage()).isEqualTo(2);
        assertThat(item.queryType()).isEqualTo(QueryType.INSERT);
    }

    /** A skipped or failed prediction row carries no probability; the queue simply omits it. */
    @Test
    void fromKeepsApprovalProbabilityNullWhenNoPredictionScored() {
        var pending = new PendingReview(
                UUID.randomUUID(), UUID.randomUUID(), "Staging",
                UUID.randomUUID(), "bob@example.com",
                "SELECT 1", QueryType.SELECT, null,
                UUID.randomUUID(), RiskLevel.LOW, 5, "fine",
                null, 1, Instant.parse("2025-01-15T10:00:00Z"));

        var item = PendingReviewItem.from(pending);

        assertThat(item.approvalProbability()).isNull();
        assertThat(item.aiAnalysis()).isNotNull();
        assertThat(item.sqlReviewBlockingCount()).isZero();
    }

    /** #864: the queue row says how many BLOCK findings kept the query from auto-approving. */
    @Test
    void fromCarriesTheSqlReviewBlockingCount() {
        var pending = new PendingReview(
                UUID.randomUUID(), UUID.randomUUID(), "Staging",
                UUID.randomUUID(), "bob@example.com",
                "SELECT * FROM t", QueryType.SELECT, null,
                null, null, null, null,
                null, 1, Instant.parse("2025-01-15T10:00:00Z"),
                null, null, null, 3);

        var item = PendingReviewItem.from(pending);

        assertThat(item.sqlReviewBlockingCount()).isEqualTo(3);
        assertThat(item.delegatedFor()).isNull();
    }

    @Test
    void fromMapsReviewProgressAndItsApprovers() {
        var annId = UUID.randomUUID();
        var oluId = UUID.randomUUID();
        var progress = new ReviewProgressSummary(4, 2, 3, 2, 1, List.of(
                new ApproverRef(annId, "ann@example.com", "Ann", "REVIEWER",
                        new ApproverRef(oluId, "olu@example.com", "Olu", "ADMIN", null))));
        var pending = new PendingReview(
                UUID.randomUUID(), UUID.randomUUID(), "Production",
                UUID.randomUUID(), "alice@example.com",
                "SELECT 1", QueryType.SELECT, null,
                null, null, null, null,
                null, 2, Instant.parse("2025-01-15T10:00:00Z"),
                null, null, null, 0, null, progress);

        var item = PendingReviewItem.from(pending).reviewProgress();

        assertThat(item.currentStage()).isEqualTo(4);
        assertThat(item.stagePosition()).isEqualTo(2);
        assertThat(item.totalStages()).isEqualTo(3);
        assertThat(item.requiredApprovals()).isEqualTo(2);
        assertThat(item.approvalsGranted()).isEqualTo(1);
        assertThat(item.approvers()).containsExactly(new PendingReviewItem.ApproverItem(annId,
                "ann@example.com", "Ann", "REVIEWER", new PendingReviewItem.ApproverItem(oluId,
                "olu@example.com", "Olu", "ADMIN", null)));
    }

    @Test
    void fromLeavesReviewProgressNullWhenThereIsNone() {
        var pending = new PendingReview(
                UUID.randomUUID(), UUID.randomUUID(), "Staging",
                UUID.randomUUID(), "bob@example.com",
                "SELECT 1", QueryType.SELECT, null,
                null, null, null, null,
                null, 1, Instant.parse("2025-01-15T10:00:00Z"));

        assertThat(PendingReviewItem.from(pending).reviewProgress()).isNull();
    }
}
