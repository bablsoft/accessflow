package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.QueryDetailView;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.workflow.internal.ReviewProgress.PendingApprover;
import com.bablsoft.accessflow.workflow.internal.ReviewProgress.StageState;
import com.bablsoft.accessflow.workflow.internal.routing.RoutingDecisionService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReviewProgressServiceTest {

    @Mock ReviewPlanLookupService reviewPlanLookupService;
    @Mock RoutingDecisionService routingDecisionService;
    @Mock UserQueryService userQueryService;
    @InjectMocks ReviewProgressService service;

    private final UUID queryId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();
    private final UUID submitterId = UUID.randomUUID();
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @Test
    void emptyWhenQueryIsNotPendingReview() {
        assertThat(service.forQuery(query(QueryStatus.APPROVED, null, List.of()))).isEmpty();
        verifyNoInteractions(reviewPlanLookupService);
    }

    @Test
    void emptyWhenDatasourceHasNoPlan() {
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.empty());

        assertThat(service.forQuery(pending(List.of()))).isEmpty();
    }

    @Test
    void emptyWhenPlanHasNoApproverRules() {
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(plan(1, List.of())));

        assertThat(service.forQuery(pending(List.of()))).isEmpty();
    }

    @Test
    void singleStagePartialApprovalListsRemainingRules() {
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.of(
                plan(2, List.of(new ApproverRule(alice, null, 1), new ApproverRule(bob, null, 1),
                        new ApproverRule(null, "ADMIN", 1)))));
        when(routingDecisionService.findEffectiveMinApprovals(queryId))
                .thenReturn(Optional.empty());
        when(userQueryService.findById(bob)).thenReturn(Optional.of(user(bob, "bob", true)));

        var progress = service.forQuery(pending(List.of(approval(alice, 1, null)))).orElseThrow();

        assertThat(progress.currentStage()).isEqualTo(1);
        assertThat(progress.requiredApprovals()).isEqualTo(2);
        assertThat(progress.stages()).hasSize(1);
        var stage = progress.stages().get(0);
        assertThat(stage.approvalsGranted()).isEqualTo(1);
        assertThat(stage.state()).isEqualTo(StageState.CURRENT);
        assertThat(stage.pendingApprovers()).containsExactly(
                new PendingApprover(new QueryDetailView.ReviewerRef(bob, "bob@example.com",
                        "Display bob", "REVIEWER"), null),
                new PendingApprover(null, "ADMIN"));
    }

    @Test
    void multiStageReportsCompletedCurrentAndUpcoming() {
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.of(
                plan(1, List.of(new ApproverRule(null, "REVIEWER", 1),
                        new ApproverRule(null, "ADMIN", 2), new ApproverRule(null, "DBA", 3)))));
        when(routingDecisionService.findEffectiveMinApprovals(queryId))
                .thenReturn(Optional.empty());

        var progress = service.forQuery(pending(List.of(approval(alice, 1, null)))).orElseThrow();

        assertThat(progress.currentStage()).isEqualTo(2);
        assertThat(progress.stages()).extracting(ReviewProgress.StageProgress::state)
                .containsExactly(StageState.COMPLETED, StageState.CURRENT, StageState.UPCOMING);
        assertThat(progress.stages().get(0).pendingApprovers()).isEmpty();
        assertThat(progress.stages().get(1).pendingApprovers())
                .containsExactly(new PendingApprover(null, "ADMIN"));
        assertThat(progress.stages().get(2).pendingApprovers())
                .containsExactly(new PendingApprover(null, "DBA"));
    }

    @Test
    void routingOverrideRaisesRequiredApprovals() {
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.of(
                plan(1, List.of(new ApproverRule(null, "REVIEWER", 1)))));
        when(routingDecisionService.findEffectiveMinApprovals(queryId))
                .thenReturn(Optional.of(3));

        var progress = service.forQuery(pending(List.of(approval(alice, 1, null)))).orElseThrow();

        assertThat(progress.requiredApprovals()).isEqualTo(3);
        assertThat(progress.stages().get(0).state()).isEqualTo(StageState.CURRENT);
    }

    @Test
    void namedRuleIsDroppedWhenInactiveSubmitterOnBehalfOfOrDelegatedFor() {
        var inactive = UUID.randomUUID();
        var human = UUID.randomUUID();
        var unknown = UUID.randomUUID();
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.of(
                plan(3, List.of(new ApproverRule(submitterId, null, 1),
                        new ApproverRule(human, null, 1), new ApproverRule(inactive, null, 1),
                        new ApproverRule(unknown, null, 1), new ApproverRule(bob, null, 1)))));
        when(routingDecisionService.findEffectiveMinApprovals(queryId))
                .thenReturn(Optional.empty());
        when(userQueryService.findById(inactive))
                .thenReturn(Optional.of(user(inactive, "gone", false)));
        when(userQueryService.findById(unknown)).thenReturn(Optional.empty());

        // alice approved under bob's delegated authority, so bob's vote is already spent.
        var progress = service.forQuery(query(QueryStatus.PENDING_REVIEW, human,
                List.of(approval(alice, 1, bob)))).orElseThrow();

        assertThat(progress.stages().get(0).pendingApprovers()).isEmpty();
    }

    @Test
    void duplicateRulesCollapseAndNonApprovalsDoNotCount() {
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.of(
                plan(1, List.of(new ApproverRule(null, "Admin", 1),
                        new ApproverRule(null, "ADMIN", 1), new ApproverRule(bob, null, 1),
                        new ApproverRule(bob, null, 1), new ApproverRule(null, null, 1)))));
        when(routingDecisionService.findEffectiveMinApprovals(queryId))
                .thenReturn(Optional.empty());
        var changes = new QueryDetailView.ReviewDecisionView(UUID.randomUUID(),
                new QueryDetailView.ReviewerRef(bob, "bob@example.com", "Bob", "REVIEWER"),
                DecisionType.REQUESTED_CHANGES, "add a LIMIT", 1, Instant.now());

        var progress = service.forQuery(pending(List.of(changes))).orElseThrow();

        // bob requested changes: no approval is counted, but his one vote at this stage is spent,
        // so he is no longer someone the stage is waiting on.
        var stage = progress.stages().get(0);
        assertThat(stage.approvalsGranted()).isZero();
        assertThat(stage.pendingApprovers()).containsExactly(new PendingApprover(null, "Admin"));
    }

    @Test
    void aRuleCarryingBothAUserAndARoleKeepsItsRoleOnceTheUserHasVoted() {
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.of(
                plan(2, List.of(new ApproverRule(alice, "Release Manager", 1),
                        new ApproverRule(bob, "Release Manager", 1)))));
        when(routingDecisionService.findEffectiveMinApprovals(queryId))
                .thenReturn(Optional.empty());
        when(userQueryService.findById(bob)).thenReturn(Optional.of(user(bob, "bob", true)));

        var progress = service.forQuery(pending(List.of(approval(alice, 1, null)))).orElseThrow();

        // Any Release Manager may still decide, so the role outlives alice's spent vote.
        assertThat(progress.stages().get(0).pendingApprovers()).containsExactly(
                new PendingApprover(null, "Release Manager"),
                new PendingApprover(new QueryDetailView.ReviewerRef(bob, "bob@example.com",
                        "Display bob", "REVIEWER"), null));
    }

    @Test
    void fallsBackToMaxStageWhenEveryStageIsSatisfied() {
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.of(
                plan(1, List.of(new ApproverRule(null, "REVIEWER", 1)))));
        when(routingDecisionService.findEffectiveMinApprovals(queryId))
                .thenReturn(Optional.empty());

        var progress = service.forQuery(pending(List.of(approval(alice, 1, null)))).orElseThrow();

        assertThat(progress.currentStage()).isEqualTo(1);
        assertThat(progress.stages().get(0).state()).isEqualTo(StageState.COMPLETED);
    }

    private ReviewPlanSnapshot plan(int minApprovals, List<ApproverRule> approvers) {
        var maxStage = approvers.stream().mapToInt(ApproverRule::stage).max().orElse(1);
        return new ReviewPlanSnapshot(UUID.randomUUID(), organizationId, true, true, minApprovals,
                false, maxStage, approvers, List.of());
    }

    private QueryDetailView.ReviewDecisionView approval(UUID reviewer, int stage, UUID delegator) {
        return new QueryDetailView.ReviewDecisionView(UUID.randomUUID(),
                new QueryDetailView.ReviewerRef(reviewer, "r@example.com", "R", "REVIEWER"),
                DecisionType.APPROVED, null, stage, Instant.now(),
                delegator == null ? null
                        : new QueryDetailView.ReviewerRef(delegator, "d@example.com", "D", "ADMIN"));
    }

    private UserView user(UUID id, String name, boolean active) {
        return new UserView(id, name + "@example.com", "Display " + name, UserRoleType.REVIEWER,
                organizationId, active, AuthProviderType.LOCAL, null, Instant.now(), null, false,
                Instant.now());
    }

    private QueryDetailView pending(List<QueryDetailView.ReviewDecisionView> decisions) {
        return query(QueryStatus.PENDING_REVIEW, null, decisions);
    }

    private QueryDetailView query(QueryStatus status, UUID onBehalfOf,
                                  List<QueryDetailView.ReviewDecisionView> decisions) {
        var now = Instant.now();
        return new QueryDetailView(queryId, datasourceId, "Prod PG", DbType.POSTGRESQL,
                organizationId, submitterId, "sub@example.com", "Sub", "SELECT 1",
                QueryType.SELECT, status, null, null, null, null, null, null, null, null, null,
                "Plan", 24, null, null, decisions, null, null, null, null, null, null, now, now,
                onBehalfOf, null);
    }

    // ---------------------------------------------------------------- queue rows (#1363)

    private com.bablsoft.accessflow.core.api.ReviewDecisionSnapshot decision(
            UUID reviewer, int stage, DecisionType type) {
        return new com.bablsoft.accessflow.core.api.ReviewDecisionSnapshot(UUID.randomUUID(),
                queryId, reviewer, type, null, stage, Instant.now());
    }

    @Test
    void forQueueCountsApprovalsAtTheCurrentStageInDecisionOrder() {
        var plan = plan(2, List.of(new ApproverRule(null, "REVIEWER", 1)));
        var first = decision(alice, 1, DecisionType.APPROVED);

        var progress = ReviewProgressService.forQueue(plan,
                List.of(first, decision(bob, 1, DecisionType.REQUESTED_CHANGES)), 2).orElseThrow();

        assertThat(progress.currentStage()).isEqualTo(1);
        assertThat(progress.stagePosition()).isEqualTo(1);
        assertThat(progress.totalStages()).isEqualTo(1);
        assertThat(progress.requiredApprovals()).isEqualTo(2);
        assertThat(progress.approvals()).containsExactly(first);
    }

    @Test
    void forQueueReportsOnlyTheStageTheQueryIsWaitingOn() {
        var plan = plan(1, List.of(new ApproverRule(alice, null, 1),
                new ApproverRule(bob, null, 4), new ApproverRule(null, "ADMIN", 4)));

        var progress = ReviewProgressService.forQueue(plan,
                List.of(decision(alice, 1, DecisionType.APPROVED)), 1).orElseThrow();

        // Stage numbers may have gaps: stage 4 is the plan's second stage.
        assertThat(progress.currentStage()).isEqualTo(4);
        assertThat(progress.stagePosition()).isEqualTo(2);
        assertThat(progress.totalStages()).isEqualTo(2);
        assertThat(progress.approvals()).isEmpty();
    }

    @Test
    void forQueueTakesTheRequiredCountItIsGiven() {
        var plan = plan(1, List.of(new ApproverRule(null, "REVIEWER", 1)));

        var progress = ReviewProgressService.forQueue(plan,
                List.of(decision(alice, 1, DecisionType.APPROVED)), 3).orElseThrow();

        // With the plan's own minimum of 1 the stage would read as satisfied.
        assertThat(progress.requiredApprovals()).isEqualTo(3);
        assertThat(progress.approvals()).hasSize(1);
    }

    @Test
    void forQueueIsEmptyWithoutApproverRules() {
        assertThat(ReviewProgressService.forQueue(null, List.of(), 1)).isEmpty();
        assertThat(ReviewProgressService.forQueue(plan(1, List.of()), List.of(), 1)).isEmpty();
        assertThat(ReviewProgressService.forQueue(new ReviewPlanSnapshot(UUID.randomUUID(),
                organizationId, true, true, 1, false, 1, null, List.of()), List.of(), 1)).isEmpty();
    }
}
