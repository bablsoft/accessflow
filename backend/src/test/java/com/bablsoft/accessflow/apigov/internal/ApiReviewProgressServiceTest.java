package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiReviewProgressView.StageState;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiReviewDecisionEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ApiReviewProgressServiceTest {

    @Mock private ApiConnectorRepository connectorRepository;
    @Mock private ReviewPlanLookupService reviewPlanLookupService;
    @Mock private UserQueryService userQueryService;

    private ApiReviewProgressService service;

    private final UUID orgId = UUID.randomUUID();
    private final UUID connectorId = UUID.randomUUID();
    private final UUID planId = UUID.randomUUID();
    private final UUID submitter = UUID.randomUUID();
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new ApiReviewProgressService(connectorRepository, reviewPlanLookupService,
                userQueryService);
    }

    @Test
    void emptyWhenRequestIsNotPendingReview() {
        var result = service.forRequest(request(QueryStatus.APPROVED, 1), List.of());

        assertThat(result).isEmpty();
        verifyNoInteractions(connectorRepository, reviewPlanLookupService, userQueryService);
    }

    @Test
    void reportsCountsWithNobodyNamedWhenConnectorHasNoPlan() {
        var connector = connector(null);
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector));

        var progress = service.forRequest(request(QueryStatus.PENDING_REVIEW, 2),
                List.of(decision(alice, null, DecisionType.APPROVED, 1))).orElseThrow();

        assertThat(progress.currentStage()).isEqualTo(1);
        assertThat(progress.requiredApprovals()).isEqualTo(2);
        assertThat(progress.stages()).hasSize(1);
        var stage = progress.stages().getFirst();
        assertThat(stage.stage()).isEqualTo(1);
        assertThat(stage.approvalsGranted()).isEqualTo(1);
        assertThat(stage.state()).isEqualTo(StageState.CURRENT);
        assertThat(stage.pendingApprovers()).isEmpty();
    }

    @Test
    void reportsCountsWhenConnectorOrPlanIsGone() {
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.empty());

        var missingConnector = service.forRequest(request(QueryStatus.PENDING_REVIEW, 1), List.of());

        assertThat(missingConnector.orElseThrow().stages().getFirst().pendingApprovers()).isEmpty();

        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector(planId)));
        when(reviewPlanLookupService.findById(planId)).thenReturn(Optional.empty());

        var missingPlan = service.forRequest(request(QueryStatus.PENDING_REVIEW, 1), List.of());

        assertThat(missingPlan.orElseThrow().stages().getFirst().pendingApprovers()).isEmpty();
    }

    @Test
    void toleratesAPlanWithoutAnApproverList() {
        givenPlan(null);

        var progress = service.forRequest(request(QueryStatus.PENDING_REVIEW, 1), List.of());

        assertThat(progress.orElseThrow().stages().getFirst().pendingApprovers()).isEmpty();
    }

    @Test
    void listsNamedUsersAndRolesStillAwaited() {
        givenPlan(List.of(new ApproverRule(alice, null, 1), new ApproverRule(bob, null, 1),
                new ApproverRule(null, "REVIEWER", 1)));
        when(userQueryService.findById(bob)).thenReturn(Optional.of(user(bob, "Bob", true)));

        var progress = service.forRequest(request(QueryStatus.PENDING_REVIEW, 2),
                List.of(decision(alice, null, DecisionType.APPROVED, 1))).orElseThrow();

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
    void dropsInactiveUnknownSubmitterOnBehalfOfAndDelegatedForUsers() {
        var onBehalfOf = UUID.randomUUID();
        var inactive = UUID.randomUUID();
        var unknown = UUID.randomUUID();
        var delegate = UUID.randomUUID();
        givenPlan(List.of(new ApproverRule(submitter, null, 1), new ApproverRule(onBehalfOf, null, 1),
                new ApproverRule(inactive, null, 1), new ApproverRule(unknown, null, 1),
                new ApproverRule(alice, null, 1), new ApproverRule(bob, null, 1)));
        when(userQueryService.findById(inactive)).thenReturn(Optional.of(user(inactive, "Gone", false)));
        when(userQueryService.findById(unknown)).thenReturn(Optional.empty());
        var request = request(QueryStatus.PENDING_REVIEW, 3);
        request.setOnBehalfOfUserId(onBehalfOf);

        // The delegate's vote spends alice's authority; bob's own changes-request spends his.
        var progress = service.forRequest(request, List.of(
                decision(delegate, alice, DecisionType.APPROVED, 1),
                decision(bob, null, DecisionType.REQUESTED_CHANGES, 1))).orElseThrow();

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
                List.of(decision(alice, null, DecisionType.APPROVED, 2))).orElseThrow();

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
                List.of(decision(alice, null, DecisionType.APPROVED, 1))).orElseThrow();

        // Any Release Manager may still decide, so the role outlives alice's spent vote.
        var pending = progress.stages().getFirst().pendingApprovers();
        assertThat(pending).hasSize(2);
        assertThat(pending.get(0).role()).isEqualTo("Release Manager");
        assertThat(pending.get(1).user().id()).isEqualTo(bob);
    }

    @Test
    void completedStageNamesNobody() {
        var progress = service.forRequest(request(QueryStatus.PENDING_REVIEW, 1),
                List.of(decision(alice, null, DecisionType.APPROVED, 1))).orElseThrow();

        var stage = progress.stages().getFirst();
        assertThat(stage.state()).isEqualTo(StageState.COMPLETED);
        assertThat(stage.pendingApprovers()).isEmpty();
        verifyNoInteractions(connectorRepository, reviewPlanLookupService);
    }

    private void givenPlan(List<ApproverRule> approvers) {
        when(connectorRepository.findById(connectorId)).thenReturn(Optional.of(connector(planId)));
        when(reviewPlanLookupService.findById(planId)).thenReturn(Optional.of(
                new ReviewPlanSnapshot(planId, orgId, true, true, 1, false, 1, approvers, List.of())));
    }

    private ApiConnectorEntity connector(UUID reviewPlanId) {
        var connector = new ApiConnectorEntity();
        connector.setId(connectorId);
        connector.setReviewPlanId(reviewPlanId);
        return connector;
    }

    private ApiRequestEntity request(QueryStatus status, int requiredApprovals) {
        var request = new ApiRequestEntity();
        request.setId(UUID.randomUUID());
        request.setConnectorId(connectorId);
        request.setOrganizationId(orgId);
        request.setSubmittedBy(submitter);
        request.setStatus(status);
        request.setRequiredApprovals(requiredApprovals);
        return request;
    }

    private static ApiReviewDecisionEntity decision(UUID reviewer, UUID onBehalfOf, DecisionType type,
                                                    int stage) {
        var decision = new ApiReviewDecisionEntity();
        decision.setId(UUID.randomUUID());
        decision.setReviewerId(reviewer);
        decision.setOnBehalfOfUserId(onBehalfOf);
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
