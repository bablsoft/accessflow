package com.bablsoft.accessflow.deploygov.internal;

import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewProgressView.StageState;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentEnvironmentEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentPipelineEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentReviewDecisionEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentEnvironmentRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DeploymentReviewProgressServiceTest {

    @Mock private DeploymentPipelineRepository pipelineRepository;
    @Mock private DeploymentEnvironmentRepository environmentRepository;
    @Mock private ReviewPlanLookupService reviewPlanLookupService;
    @Mock private UserQueryService userQueryService;

    private DeploymentReviewProgressService service;

    private final UUID orgId = UUID.randomUUID();
    private final UUID pipelineId = UUID.randomUUID();
    private final UUID environmentId = UUID.randomUUID();
    private final UUID planId = UUID.randomUUID();
    private final UUID submitter = UUID.randomUUID();
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new DeploymentReviewProgressService(pipelineRepository, environmentRepository,
                reviewPlanLookupService, userQueryService);
    }

    @Test
    void emptyWhenRequestIsNotPendingReview() {
        var result = service.forRequest(request(QueryStatus.APPROVED, 1), List.of());

        assertThat(result).isEmpty();
        verifyNoInteractions(pipelineRepository, environmentRepository, reviewPlanLookupService,
                userQueryService);
    }

    @Test
    void reportsCountsWithNobodyNamedWhenNeitherLevelHasAPlan() {
        givenPipelineAndEnvironment(null, null);

        var progress = service.forRequest(request(QueryStatus.PENDING_REVIEW, 2),
                List.of(decision(alice, DecisionType.APPROVED, 1))).orElseThrow();

        assertThat(progress.currentStage()).isEqualTo(1);
        assertThat(progress.requiredApprovals()).isEqualTo(2);
        assertThat(progress.stages()).hasSize(1);
        var stage = progress.stages().getFirst();
        assertThat(stage.stage()).isEqualTo(1);
        assertThat(stage.approvalsGranted()).isEqualTo(1);
        assertThat(stage.state()).isEqualTo(StageState.CURRENT);
        assertThat(stage.pendingApprovers()).isEmpty();
        verifyNoInteractions(reviewPlanLookupService);
    }

    @Test
    void reportsCountsWhenThePipelineEnvironmentOrPlanIsGone() {
        when(pipelineRepository.findById(pipelineId)).thenReturn(Optional.empty());
        when(environmentRepository.findById(environmentId))
                .thenReturn(Optional.of(environment(planId)));

        assertThat(pendingOf(request(QueryStatus.PENDING_REVIEW, 1))).isEmpty();

        when(pipelineRepository.findById(pipelineId)).thenReturn(Optional.of(pipeline(planId)));
        when(environmentRepository.findById(environmentId)).thenReturn(Optional.empty());

        assertThat(pendingOf(request(QueryStatus.PENDING_REVIEW, 1))).isEmpty();

        givenPipelineAndEnvironment(planId, null);
        when(reviewPlanLookupService.findById(planId)).thenReturn(Optional.empty());

        assertThat(pendingOf(request(QueryStatus.PENDING_REVIEW, 1))).isEmpty();
    }

    @Test
    void toleratesAPlanWithoutAnApproverList() {
        givenPlan(null);

        assertThat(pendingOf(request(QueryStatus.PENDING_REVIEW, 1))).isEmpty();
    }

    @Test
    void theEnvironmentPlanWinsOverThePipelinePlan() {
        var environmentPlan = UUID.randomUUID();
        givenPipelineAndEnvironment(planId, environmentPlan);
        when(reviewPlanLookupService.findById(environmentPlan)).thenReturn(Optional.of(
                plan(environmentPlan, List.of(new ApproverRule(null, "Release Manager", 1)))));

        var pending = pendingOf(request(QueryStatus.PENDING_REVIEW, 1));

        assertThat(pending).singleElement()
                .satisfies(p -> assertThat(p.role()).isEqualTo("Release Manager"));
        verify(reviewPlanLookupService, never()).findById(planId);
    }

    @Test
    void listsNamedUsersAndRolesStillAwaited() {
        givenPlan(List.of(new ApproverRule(alice, null, 1), new ApproverRule(bob, null, 1),
                new ApproverRule(null, "REVIEWER", 1)));
        when(userQueryService.findById(bob)).thenReturn(Optional.of(user(bob, "Bob", true)));

        var progress = service.forRequest(request(QueryStatus.PENDING_REVIEW, 2),
                List.of(decision(alice, DecisionType.APPROVED, 1))).orElseThrow();

        var stage = progress.stages().getFirst();
        assertThat(stage.approvalsGranted()).isEqualTo(1);
        assertThat(stage.pendingApprovers()).hasSize(2);
        var named = stage.pendingApprovers().get(0);
        assertThat(named.role()).isNull();
        assertThat(named.user().id()).isEqualTo(bob);
        assertThat(named.user().email()).isEqualTo(bob + "@example.com");
        assertThat(named.user().displayName()).isEqualTo("Bob");
        assertThat(named.user().roleName()).isEqualTo("REVIEWER");
        var role = stage.pendingApprovers().get(1);
        assertThat(role.user()).isNull();
        assertThat(role.role()).isEqualTo("REVIEWER");
    }

    @Test
    void dropsInactiveUnknownSubmitterOnBehalfOfAndAlreadyDecidedUsers() {
        var onBehalfOf = UUID.randomUUID();
        var inactive = UUID.randomUUID();
        var unknown = UUID.randomUUID();
        givenPlan(List.of(new ApproverRule(submitter, null, 1), new ApproverRule(onBehalfOf, null, 1),
                new ApproverRule(inactive, null, 1), new ApproverRule(unknown, null, 1),
                new ApproverRule(alice, null, 1), new ApproverRule(bob, null, 1)));
        when(userQueryService.findById(inactive)).thenReturn(Optional.of(user(inactive, "Gone", false)));
        when(userQueryService.findById(unknown)).thenReturn(Optional.empty());
        var request = request(QueryStatus.PENDING_REVIEW, 3);
        request.setOnBehalfOfUserId(onBehalfOf);

        // A changes-request spends bob's vote as surely as alice's approval spends hers.
        var progress = service.forRequest(request, List.of(
                decision(alice, DecisionType.APPROVED, 1),
                decision(bob, DecisionType.REQUESTED_CHANGES, 1))).orElseThrow();

        var stage = progress.stages().getFirst();
        assertThat(stage.approvalsGranted()).isEqualTo(1);
        assertThat(stage.pendingApprovers()).isEmpty();
    }

    @Test
    void collapsesDuplicateRulesAndIgnoresOtherStages() {
        givenPlan(List.of(new ApproverRule(alice, null, 1), new ApproverRule(alice, null, 1),
                new ApproverRule(null, "Reviewer", 1), new ApproverRule(null, "REVIEWER", 1),
                new ApproverRule(null, null, 1),
                new ApproverRule(bob, null, 2), new ApproverRule(null, "ADMIN", 2)));
        when(userQueryService.findById(alice)).thenReturn(Optional.of(user(alice, "Alice", true)));

        // A stage-2 decision is not counted and spends nothing at stage 1.
        var progress = service.forRequest(request(QueryStatus.PENDING_REVIEW, 1),
                List.of(decision(alice, DecisionType.APPROVED, 2))).orElseThrow();

        var stage = progress.stages().getFirst();
        assertThat(stage.approvalsGranted()).isZero();
        assertThat(stage.pendingApprovers()).hasSize(2);
        assertThat(stage.pendingApprovers().get(0).user().id()).isEqualTo(alice);
        assertThat(stage.pendingApprovers().get(1).role()).isEqualTo("Reviewer");
    }

    @Test
    void aRuleCarryingBothAUserAndARoleKeepsItsRoleOnceTheUserHasVoted() {
        givenPlan(List.of(new ApproverRule(alice, "Release Manager", 1),
                new ApproverRule(bob, "Release Manager", 1)));
        when(userQueryService.findById(bob)).thenReturn(Optional.of(user(bob, "Bob", true)));

        var progress = service.forRequest(request(QueryStatus.PENDING_REVIEW, 2),
                List.of(decision(alice, DecisionType.APPROVED, 1))).orElseThrow();

        // Any Release Manager may still decide, so the role outlives alice's spent vote.
        var pending = progress.stages().getFirst().pendingApprovers();
        assertThat(pending).hasSize(2);
        assertThat(pending.get(0).role()).isEqualTo("Release Manager");
        assertThat(pending.get(1).user().id()).isEqualTo(bob);
    }

    @Test
    void completedStageNamesNobody() {
        var progress = service.forRequest(request(QueryStatus.PENDING_REVIEW, 1),
                List.of(decision(alice, DecisionType.APPROVED, 1))).orElseThrow();

        var stage = progress.stages().getFirst();
        assertThat(stage.state()).isEqualTo(StageState.COMPLETED);
        assertThat(stage.pendingApprovers()).isEmpty();
        verifyNoInteractions(pipelineRepository, environmentRepository, reviewPlanLookupService);
    }

    private List<com.bablsoft.accessflow.deploygov.api.DeploymentReviewProgressView.PendingApprover>
            pendingOf(DeploymentRequestEntity request) {
        return service.forRequest(request, List.of()).orElseThrow().stages().getFirst()
                .pendingApprovers();
    }

    private void givenPlan(List<ApproverRule> approvers) {
        givenPipelineAndEnvironment(planId, null);
        when(reviewPlanLookupService.findById(planId)).thenReturn(Optional.of(plan(planId, approvers)));
    }

    private void givenPipelineAndEnvironment(UUID pipelinePlanId, UUID environmentPlanId) {
        when(pipelineRepository.findById(pipelineId))
                .thenReturn(Optional.of(pipeline(pipelinePlanId)));
        when(environmentRepository.findById(environmentId))
                .thenReturn(Optional.of(environment(environmentPlanId)));
    }

    private ReviewPlanSnapshot plan(UUID id, List<ApproverRule> approvers) {
        return new ReviewPlanSnapshot(id, orgId, true, true, 1, false, 1, approvers, List.of());
    }

    private DeploymentPipelineEntity pipeline(UUID reviewPlanId) {
        var pipeline = new DeploymentPipelineEntity();
        pipeline.setId(pipelineId);
        pipeline.setReviewPlanId(reviewPlanId);
        return pipeline;
    }

    private DeploymentEnvironmentEntity environment(UUID reviewPlanId) {
        var environment = new DeploymentEnvironmentEntity();
        environment.setId(environmentId);
        environment.setReviewPlanId(reviewPlanId);
        return environment;
    }

    private DeploymentRequestEntity request(QueryStatus status, int requiredApprovals) {
        var request = new DeploymentRequestEntity();
        request.setId(UUID.randomUUID());
        request.setPipelineId(pipelineId);
        request.setEnvironmentId(environmentId);
        request.setOrganizationId(orgId);
        request.setSubmittedBy(submitter);
        request.setStatus(status);
        request.setRequiredApprovals(requiredApprovals);
        return request;
    }

    private static DeploymentReviewDecisionEntity decision(UUID reviewer, DecisionType type,
                                                           int stage) {
        var decision = new DeploymentReviewDecisionEntity();
        decision.setId(UUID.randomUUID());
        decision.setReviewerId(reviewer);
        decision.setDecision(type);
        decision.setStage(stage);
        return decision;
    }

    private UserView user(UUID id, String name, boolean active) {
        return new UserView(id, id + "@example.com", name, UserRoleType.REVIEWER, null, "REVIEWER",
                orgId, active, AuthProviderType.LOCAL, null, null, "en", false, false, null, null,
                null);
    }
}
