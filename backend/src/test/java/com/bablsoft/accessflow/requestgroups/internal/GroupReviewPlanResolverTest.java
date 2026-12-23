package com.bablsoft.accessflow.requestgroups.internal;

import com.bablsoft.accessflow.apigov.api.ApiConnectorGovernanceView;
import com.bablsoft.accessflow.apigov.api.ApiConnectorLookupService;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.ReviewerEligibilityService;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupTargetKind;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupEntity;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupItemEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GroupReviewPlanResolverTest {

    @Mock
    private ReviewPlanLookupService reviewPlanLookupService;
    @Mock
    private ReviewerEligibilityService reviewerEligibilityService;
    @Mock
    private ApiConnectorLookupService apiConnectorLookupService;
    @InjectMocks
    private GroupReviewPlanResolver resolver;

    private RequestGroupEntity group;

    @BeforeEach
    void setUp() {
        group = new RequestGroupEntity();
        group.setId(UUID.randomUUID());
        group.setOrganizationId(UUID.randomUUID());
        lenient().when(reviewerEligibilityService.findEligibleReviewerIds(any()))
                .thenReturn(Optional.empty());
    }

    private RequestGroupItemEntity queryItem(UUID datasourceId) {
        var item = new RequestGroupItemEntity();
        item.setId(UUID.randomUUID());
        item.setTargetKind(RequestGroupTargetKind.QUERY);
        item.setDatasourceId(datasourceId);
        return item;
    }

    private RequestGroupItemEntity apiItem(UUID connectorId) {
        var item = new RequestGroupItemEntity();
        item.setId(UUID.randomUUID());
        item.setTargetKind(RequestGroupTargetKind.API_CALL);
        item.setApiConnectorId(connectorId);
        return item;
    }

    private void givenConnector(UUID connectorId, UUID reviewPlanId) {
        when(apiConnectorLookupService.findGovernanceView(connectorId, group.getOrganizationId()))
                .thenReturn(Optional.of(new ApiConnectorGovernanceView(connectorId,
                        group.getOrganizationId(), "crm", ApiProtocol.REST, true, true, reviewPlanId,
                        false, false)));
    }

    private ReviewPlanSnapshot plan(int minApprovals, ApproverRule... approvers) {
        return new ReviewPlanSnapshot(UUID.randomUUID(), group.getOrganizationId(), false, true,
                minApprovals, false, 1, List.of(approvers), List.of());
    }

    @Test
    void requiredApprovalsIsMaxAcrossMemberPlansAndApproversAreUnioned() {
        var ds1 = UUID.randomUUID();
        var ds2 = UUID.randomUUID();
        var approverA = UUID.randomUUID();
        var approverB = UUID.randomUUID();
        when(reviewPlanLookupService.findForDatasource(ds1))
                .thenReturn(Optional.of(plan(1, new ApproverRule(approverA, null, 1))));
        when(reviewPlanLookupService.findForDatasource(ds2))
                .thenReturn(Optional.of(plan(2, new ApproverRule(approverB, "REVIEWER", 1))));

        var resolution = resolver.resolve(group, List.of(queryItem(ds1), queryItem(ds2)));

        assertThat(resolution.requiresHumanApproval()).isTrue();
        assertThat(resolution.requiredApprovals()).isEqualTo(2);
        assertThat(resolution.eligibleUserIds()).containsExactlyInAnyOrder(approverA, approverB);
        assertThat(resolution.eligibleRoleNames()).contains("REVIEWER");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aGroupNeverAppliesTheReadsShortcutWhateverRequiresAiReviewSays(boolean requiresAiReview) {
        // #1518: requires_ai_review gates only auto_approve_reads, which a group never applies — a
        // member whose plan requires human approval always sends the group to review.
        var ds = UUID.randomUUID();
        when(reviewPlanLookupService.findForDatasource(ds)).thenReturn(Optional.of(
                new ReviewPlanSnapshot(UUID.randomUUID(), group.getOrganizationId(),
                        requiresAiReview, true, 1, true, 1,
                        List.of(new ApproverRule(null, "REVIEWER", 1)), List.of())));

        var resolution = resolver.resolve(group, List.of(queryItem(ds)));

        assertThat(resolution.requiresHumanApproval()).isTrue();
        assertThat(resolution.requiredApprovals()).isEqualTo(1);
    }

    @Test
    void aQueryMemberOnAPlanlessDatasourceRequiresReview() {
        // #1517: the same query submitted alone goes to review, so bundling must not auto-approve it.
        var ds = UUID.randomUUID();
        when(reviewPlanLookupService.findForDatasource(ds)).thenReturn(Optional.empty());

        var resolution = resolver.resolve(group, List.of(queryItem(ds)));

        assertThat(resolution.requiresHumanApproval()).isTrue();
        assertThat(resolution.requiredApprovals()).isEqualTo(1);
        assertThat(resolution.eligibleRoleNames()).isEmpty();
        assertThat(resolution.eligibleUserIds()).isEmpty();
    }

    @Test
    void aPlanlessQueryMemberKeepsAHigherThresholdFromAnotherMember() {
        var planless = UUID.randomUUID();
        var planned = UUID.randomUUID();
        when(reviewPlanLookupService.findForDatasource(planless)).thenReturn(Optional.empty());
        when(reviewPlanLookupService.findForDatasource(planned))
                .thenReturn(Optional.of(plan(3, new ApproverRule(null, "REVIEWER", 1))));

        var resolution = resolver.resolve(group, List.of(queryItem(planless), queryItem(planned)));

        assertThat(resolution.requiresHumanApproval()).isTrue();
        assertThat(resolution.requiredApprovals()).isEqualTo(3);
    }

    @Test
    void anApiMemberOnAPlanlessConnectorDoesNotRequireReview() {
        var connectorId = UUID.randomUUID();
        var apiItem = apiItem(connectorId);
        givenConnector(connectorId, null);

        var resolution = resolver.resolve(group, List.of(apiItem));

        assertThat(resolution.requiresHumanApproval()).isFalse();
        assertThat(resolution.requiredApprovals()).isZero();
    }

    @Test
    void apiMemberResolvesConnectorReviewPlan() {
        var connectorId = UUID.randomUUID();
        var planId = UUID.randomUUID();
        var apiItem = apiItem(connectorId);
        givenConnector(connectorId, planId);
        when(reviewPlanLookupService.findById(planId))
                .thenReturn(Optional.of(plan(1, new ApproverRule(null, "REVIEWER", 1))));

        var resolution = resolver.resolve(group, List.of(apiItem));

        assertThat(resolution.requiresHumanApproval()).isTrue();
        assertThat(resolution.eligibleRoleNames()).contains("REVIEWER");
    }

    @Test
    void anApiMemberWhoseConnectorWasDeletedRequiresReviewAndNamesNoApprover() {
        var apiItem = apiItem(UUID.randomUUID());
        when(apiConnectorLookupService.findGovernanceView(any(), any())).thenReturn(Optional.empty());

        var resolution = resolver.resolve(group, List.of(apiItem));

        assertThat(resolution.requiresHumanApproval()).isTrue();
        assertThat(resolution.requiredApprovals()).isEqualTo(1);
        assertThat(resolution.eligibleRoleNames()).isEmpty();
        assertThat(resolution.eligibleUserIds()).isEmpty();
        assertThat(resolver.memberPlans(group, List.of(apiItem))).isEmpty();
    }

    @Test
    void aDeletedConnectorKeepsTheOtherMembersThresholdAndApprovers() {
        var ds = UUID.randomUUID();
        when(apiConnectorLookupService.findGovernanceView(any(), any())).thenReturn(Optional.empty());
        when(reviewPlanLookupService.findForDatasource(ds))
                .thenReturn(Optional.of(plan(3, new ApproverRule(null, "REVIEWER", 1))));

        var resolution = resolver.resolve(group,
                List.of(apiItem(UUID.randomUUID()), queryItem(ds)));

        assertThat(resolution.requiredApprovals()).isEqualTo(3);
        assertThat(resolution.eligibleRoleNames()).containsExactly("REVIEWER");
    }

    @Test
    void propagatesWhenConnectorLookupFails() {
        var connectorId = UUID.randomUUID();
        var apiItem = apiItem(connectorId);
        when(apiConnectorLookupService.findGovernanceView(connectorId, group.getOrganizationId()))
                .thenThrow(new RuntimeException("db down"));

        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> resolver.resolve(group, List.of(apiItem)))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    void memberPlansAreDistinctAndInMemberOrder() {
        var ds1 = UUID.randomUUID();
        var ds2 = UUID.randomUUID();
        var unplanned = UUID.randomUUID();
        var first = plan(1, new ApproverRule(UUID.randomUUID(), null, 1));
        var second = plan(2, new ApproverRule(null, "REVIEWER", 1));
        when(reviewPlanLookupService.findForDatasource(ds1)).thenReturn(Optional.of(first));
        when(reviewPlanLookupService.findForDatasource(ds2)).thenReturn(Optional.of(second));
        when(reviewPlanLookupService.findForDatasource(unplanned)).thenReturn(Optional.empty());

        var plans = resolver.memberPlans(group,
                List.of(queryItem(ds1), queryItem(unplanned), queryItem(ds2), queryItem(ds1)));

        assertThat(plans).containsExactly(first, second);
    }

    @Test
    void memberPlansPropagateALookupFailure() {
        var ds = UUID.randomUUID();
        when(reviewPlanLookupService.findForDatasource(ds)).thenThrow(new RuntimeException("gone"));

        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> resolver.memberPlans(group, List.of(queryItem(ds))))
                .isInstanceOf(RuntimeException.class);
    }
}
