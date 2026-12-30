package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.core.api.ResubmissionSource;
import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiRequestView;
import com.bablsoft.accessflow.apigov.api.ApiReviewDecisionView;
import com.bablsoft.accessflow.apigov.api.ApiReviewProgressView;
import com.bablsoft.accessflow.apigov.api.ApiReviewProgressView.PendingApprover;
import com.bablsoft.accessflow.apigov.api.ApiReviewProgressView.Stage;
import com.bablsoft.accessflow.apigov.api.ApiReviewProgressView.StageState;
import com.bablsoft.accessflow.apigov.api.ApiReviewerRef;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ApiRequestResponseTest {

    private final UUID reviewerId = UUID.randomUUID();
    private final UUID delegatorId = UUID.randomUUID();
    private final Instant decidedAt = Instant.parse("2026-12-11T10:00:00Z");

    @Test
    void mapsReviewerIdentityOnEachDecision() {
        var decisionId = UUID.randomUUID();
        var decision = new ApiReviewDecisionView(decisionId, reviewerId,
                new ApiReviewerRef(reviewerId, "bob@example.com", "Bob", "REVIEWER"),
                new ApiReviewerRef(delegatorId, "carol@example.com", "Carol", "ADMIN"),
                DecisionType.APPROVED, "lgtm", 1, decidedAt);

        var response = ApiRequestResponse.from(view(List.of(decision), null));

        assertThat(response.decisions()).hasSize(1);
        var mapped = response.decisions().getFirst();
        assertThat(mapped.id()).isEqualTo(decisionId);
        assertThat(mapped.reviewerId()).isEqualTo(reviewerId);
        assertThat(mapped.reviewer()).isEqualTo(
                new ApiRequestResponse.ReviewerRef(reviewerId, "bob@example.com", "Bob", "REVIEWER"));
        assertThat(mapped.onBehalfOf().email()).isEqualTo("carol@example.com");
        assertThat(mapped.onBehalfOf().role()).isEqualTo("ADMIN");
        assertThat(mapped.decision()).isEqualTo(DecisionType.APPROVED);
        assertThat(mapped.comment()).isEqualTo("lgtm");
        assertThat(mapped.stage()).isEqualTo(1);
        assertThat(mapped.decidedAt()).isEqualTo(decidedAt);
        assertThat(response.reviewProgress()).isNull();
    }

    @Test
    void keepsTheReviewerIdWhenTheUserNoLongerResolves() {
        var decision = new ApiReviewDecisionView(UUID.randomUUID(), reviewerId, null, null,
                DecisionType.REJECTED, null, 1, decidedAt);

        var mapped = ApiRequestResponse.from(view(List.of(decision), null)).decisions().getFirst();

        assertThat(mapped.reviewerId()).isEqualTo(reviewerId);
        assertThat(mapped.reviewer()).isNull();
        assertThat(mapped.onBehalfOf()).isNull();
    }

    @Test
    void mapsReviewProgress() {
        var progress = new ApiReviewProgressView(1, 2, List.of(new Stage(1, 1, StageState.CURRENT,
                List.of(new PendingApprover(
                                new ApiReviewerRef(reviewerId, "bob@example.com", "Bob", "REVIEWER"), null),
                        new PendingApprover(null, "ADMIN")))));

        var mapped = ApiRequestResponse.from(view(List.of(), progress)).reviewProgress();

        assertThat(mapped.currentStage()).isEqualTo(1);
        assertThat(mapped.requiredApprovals()).isEqualTo(2);
        assertThat(mapped.stages()).hasSize(1);
        var stage = mapped.stages().getFirst();
        assertThat(stage.stage()).isEqualTo(1);
        assertThat(stage.approvalsGranted()).isEqualTo(1);
        assertThat(stage.state()).isEqualTo(StageState.CURRENT);
        assertThat(stage.pendingApprovers()).hasSize(2);
        assertThat(stage.pendingApprovers().get(0).user().displayName()).isEqualTo("Bob");
        assertThat(stage.pendingApprovers().get(0).role()).isNull();
        assertThat(stage.pendingApprovers().get(1).user()).isNull();
        assertThat(stage.pendingApprovers().get(1).role()).isEqualTo("ADMIN");
    }

    @Test
    void mapsTheRecurrenceFields() {
        var until = Instant.parse("2027-01-31T00:00:00Z");
        var next = Instant.parse("2026-12-28T08:00:00Z");
        var parentId = UUID.randomUUID();
        var view = new ApiRequestView(UUID.randomUUID(), UUID.randomUUID(), "Stripe", UUID.randomUUID(),
                "u@acme.test", null, "GET", "/charges", false, QueryStatus.APPROVED,
                SubmissionReason.USER_SUBMITTED, "need", null, null, null, null, ApiBodyType.RAW,
                Map.of(), null, null, null, null, null, null, false, null, false, null, null,
                Instant.now(), List.of(), null, null, null, 0, null, null,
                "0 0 8 * * MON", until, next, "PERMISSION_LOST", parentId);

        var response = ApiRequestResponse.from(view);

        assertThat(response.recurrenceRule()).isEqualTo("0 0 8 * * MON");
        assertThat(response.recurrenceUntil()).isEqualTo(until);
        assertThat(response.recurrenceNextRunAt()).isEqualTo(next);
        assertThat(response.recurrenceHaltedReason()).isEqualTo("PERMISSION_LOST");
        assertThat(response.recurringParentId()).isEqualTo(parentId);
    }

    private ApiRequestView view(List<ApiReviewDecisionView> decisions, ApiReviewProgressView progress) {
        return new ApiRequestView(UUID.randomUUID(), UUID.randomUUID(), "Stripe", UUID.randomUUID(),
                "u@acme.test", null, "POST", "/charges", true, QueryStatus.PENDING_REVIEW,
                SubmissionReason.USER_SUBMITTED, "need", null, null, null, null, ApiBodyType.RAW,
                Map.of(), null, null, null, null, null, null, false, null, false, null, null,
                Instant.now(), decisions, null, null, null, 0, null, progress);
    }

    @Test
    void linksAResubmissionBothWays() {
        var original = new ResubmissionSource(UUID.randomUUID(), QueryStatus.REJECTED);
        var newer = UUID.randomUUID();

        var linked = ApiRequestResponse.from(resubmitted(original.id(), original, newer));
        var row = ApiRequestResponse.from(resubmitted(original.id(), null, null));

        assertThat(linked.resubmissionOfId()).isEqualTo(original.id());
        assertThat(linked.resubmissionOf())
                .isEqualTo(new ApiRequestResponse.ResubmissionOf(original.id(), QueryStatus.REJECTED));
        assertThat(linked.resubmittedAsId()).isEqualTo(newer);
        assertThat(row.resubmissionOfId()).isEqualTo(original.id());
        assertThat(row.resubmissionOf()).isNull();
    }

    private static ApiRequestView resubmitted(UUID originalId, ResubmissionSource original, UUID newer) {
        return new ApiRequestView(UUID.randomUUID(), UUID.randomUUID(), "Stripe", UUID.randomUUID(), "a@b.com",
                null, "GET", "/x", false, QueryStatus.REJECTED, SubmissionReason.USER_SUBMITTED, null, null, null,
                null, null, ApiBodyType.RAW, Map.of(), null, null, null, null, null, null, false, null, false,
                null, null, Instant.now(), List.of(), null, null, null, 0, null, null, null, null, null, null,
                null, null, null, null, originalId, original, newer);
    }
}
