package com.bablsoft.accessflow.requestgroups.internal;

import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewProgressView.PendingApprover;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewProgressView.StageState;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupStatus;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.GroupReviewDecisionEntity;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupEntity;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupItemEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GroupReviewProgressServiceTest {

    @Mock
    private GroupReviewPlanResolver reviewPlanResolver;
    @Mock
    private UserQueryService userQueryService;
    @InjectMocks
    private GroupReviewProgressService service;

    private final UUID orgId = UUID.randomUUID();
    private final UUID submitterId = UUID.randomUUID();
    private final List<RequestGroupItemEntity> items = List.of(new RequestGroupItemEntity());
    private RequestGroupEntity group;

    @BeforeEach
    void setUp() {
        group = new RequestGroupEntity();
        group.setId(UUID.randomUUID());
        group.setOrganizationId(orgId);
        group.setSubmittedBy(submitterId);
        group.setStatus(RequestGroupStatus.PENDING_REVIEW);
        group.setRequiredApprovals(2);
        group.setCurrentReviewStage(1);
    }

    @Test
    void noProgressOutsidePendingReview() {
        group.setStatus(RequestGroupStatus.APPROVED);

        assertThat(service.forGroup(group, items, List.of())).isEmpty();
        verifyNoInteractions(reviewPlanResolver, userQueryService);
    }

    @Test
    void listsNamedUsersAndRolesAcrossEveryMemberPlan() {
        var alice = UUID.randomUUID();
        var bob = UUID.randomUUID();
        when(reviewPlanResolver.memberPlans(group, items)).thenReturn(List.of(
                plan(new ApproverRule(alice, null, 1)),
                // A later stage still counts: the group pools every rule into its one stage.
                plan(new ApproverRule(bob, null, 2), new ApproverRule(null, "REVIEWER", 1))));
        when(userQueryService.findById(alice)).thenReturn(Optional.of(user(alice, "Alice", true)));
        when(userQueryService.findById(bob)).thenReturn(Optional.of(user(bob, "Bob", true)));

        var progress = service.forGroup(group, items, List.of()).orElseThrow();

        assertThat(progress.currentStage()).isEqualTo(1);
        assertThat(progress.requiredApprovals()).isEqualTo(2);
        var stage = progress.stages().getFirst();
        assertThat(stage.approvalsGranted()).isZero();
        assertThat(stage.state()).isEqualTo(StageState.CURRENT);
        assertThat(stage.pendingApprovers()).extracting(GroupReviewProgressServiceTest::label)
                .containsExactly("Alice", "Bob", "role:REVIEWER");
        assertThat(stage.pendingApprovers().getFirst().user().roleName()).isEqualTo("REVIEWER");
    }

    @Test
    void aRuleCarryingBothHalvesListsBoth() {
        var alice = UUID.randomUUID();
        when(reviewPlanResolver.memberPlans(group, items))
                .thenReturn(List.of(plan(new ApproverRule(alice, "ADMIN", 1))));
        when(userQueryService.findById(alice)).thenReturn(Optional.of(user(alice, "Alice", true)));

        var stage = service.forGroup(group, items, List.of()).orElseThrow().stages().getFirst();

        assertThat(stage.pendingApprovers()).extracting(GroupReviewProgressServiceTest::label)
                .containsExactly("Alice", "role:ADMIN");
    }

    @Test
    void dedupesUsersAndRolesNamedByMoreThanOnePlan() {
        var alice = UUID.randomUUID();
        when(reviewPlanResolver.memberPlans(group, items)).thenReturn(List.of(
                plan(new ApproverRule(alice, null, 1), new ApproverRule(null, "Reviewer", 1)),
                plan(new ApproverRule(alice, null, 1), new ApproverRule(null, "REVIEWER", 1))));
        when(userQueryService.findById(alice)).thenReturn(Optional.of(user(alice, "Alice", true)));

        var stage = service.forGroup(group, items, List.of()).orElseThrow().stages().getFirst();

        assertThat(stage.pendingApprovers()).extracting(GroupReviewProgressServiceTest::label)
                .containsExactly("Alice", "role:Reviewer");
    }

    @Test
    void skipsSpentVotesSubmitterIdentitiesAndInactiveOrMissingUsers() {
        var decided = UUID.randomUUID();
        var delegator = UUID.randomUUID();
        var delegate = UUID.randomUUID();
        var onBehalfOf = UUID.randomUUID();
        var inactive = UUID.randomUUID();
        var gone = UUID.randomUUID();
        var waiting = UUID.randomUUID();
        group.setOnBehalfOfUserId(onBehalfOf);
        when(reviewPlanResolver.memberPlans(group, items)).thenReturn(List.of(plan(
                new ApproverRule(decided, null, 1), new ApproverRule(delegator, null, 1),
                new ApproverRule(submitterId, null, 1), new ApproverRule(onBehalfOf, null, 1),
                new ApproverRule(inactive, null, 1), new ApproverRule(gone, null, 1),
                new ApproverRule(waiting, null, 1))));
        when(userQueryService.findById(inactive))
                .thenReturn(Optional.of(user(inactive, "Inactive", false)));
        when(userQueryService.findById(gone)).thenReturn(Optional.empty());
        when(userQueryService.findById(waiting))
                .thenReturn(Optional.of(user(waiting, "Waiting", true)));

        var stage = service.forGroup(group, items, List.of(
                decision(decided, null, DecisionType.APPROVED, 1),
                decision(delegate, delegator, DecisionType.REJECTED, 1))).orElseThrow()
                .stages().getFirst();

        assertThat(stage.approvalsGranted()).isEqualTo(1);
        assertThat(stage.pendingApprovers()).extracting(GroupReviewProgressServiceTest::label)
                .containsExactly("Waiting");
    }

    @Test
    void aMetThresholdIsCompletedAndNamesNobody() {
        group.setRequiredApprovals(1);

        var stage = service.forGroup(group, items,
                List.of(decision(UUID.randomUUID(), null, DecisionType.APPROVED, 1))).orElseThrow()
                .stages().getFirst();

        assertThat(stage.state()).isEqualTo(StageState.COMPLETED);
        assertThat(stage.pendingApprovers()).isEmpty();
        verifyNoInteractions(reviewPlanResolver);
    }

    @Test
    void decisionsAtAnotherStageAreNotCounted() {
        when(reviewPlanResolver.memberPlans(group, items)).thenReturn(List.of());

        var stage = service.forGroup(group, items,
                List.of(decision(UUID.randomUUID(), null, DecisionType.APPROVED, 2))).orElseThrow()
                .stages().getFirst();

        assertThat(stage.approvalsGranted()).isZero();
    }

    @Test
    void anUnresolvablePlanStillReportsCountsWithNobodyNamed() {
        when(reviewPlanResolver.memberPlans(group, items))
                .thenThrow(new IllegalStateException("connector gone"));

        var progress = service.forGroup(group, items, List.of()).orElseThrow();

        assertThat(progress.requiredApprovals()).isEqualTo(2);
        assertThat(progress.stages().getFirst().pendingApprovers()).isEmpty();
    }

    @Test
    void aPlanWithoutApproverRulesNamesNobody() {
        when(reviewPlanResolver.memberPlans(group, items)).thenReturn(List.of(new ReviewPlanSnapshot(
                UUID.randomUUID(), orgId, false, true, 2, false, 1, null, List.of())));

        assertThat(service.forGroup(group, items, List.of()).orElseThrow()
                .stages().getFirst().pendingApprovers()).isEmpty();
    }

    private static String label(PendingApprover approver) {
        return approver.user() != null ? approver.user().displayName() : "role:" + approver.role();
    }

    private ReviewPlanSnapshot plan(ApproverRule... rules) {
        return new ReviewPlanSnapshot(UUID.randomUUID(), orgId, false, true, 2, false, 1,
                List.of(rules), List.of());
    }

    private GroupReviewDecisionEntity decision(UUID reviewerId, UUID onBehalfOf, DecisionType type,
                                               int stage) {
        var decision = new GroupReviewDecisionEntity();
        decision.setId(UUID.randomUUID());
        decision.setRequestGroupId(group.getId());
        decision.setReviewerId(reviewerId);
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
