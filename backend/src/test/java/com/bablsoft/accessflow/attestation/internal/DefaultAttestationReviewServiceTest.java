package com.bablsoft.accessflow.attestation.internal;

import com.bablsoft.accessflow.apigov.api.ApiConnectorLookupService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorRef;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.SystemRolePermissions;
import com.bablsoft.accessflow.attestation.api.AttestationCampaignStatus;
import com.bablsoft.accessflow.attestation.api.AttestationItemCloseReason;
import com.bablsoft.accessflow.attestation.api.AttestationItemDecision;
import com.bablsoft.accessflow.attestation.api.AttestationReviewService.ItemDecisionOutcome;
import com.bablsoft.accessflow.attestation.api.AttestationReviewService.ReviewerContext;
import com.bablsoft.accessflow.attestation.api.AttestationReviewService.RowStatus;
import com.bablsoft.accessflow.attestation.api.AttestationReviewerNotEligibleException;
import com.bablsoft.accessflow.attestation.api.IllegalAttestationCampaignTransitionException;
import com.bablsoft.accessflow.attestation.internal.persistence.entity.AttestationCampaignEntity;
import com.bablsoft.accessflow.attestation.internal.persistence.entity.AttestationItemEntity;
import com.bablsoft.accessflow.attestation.internal.persistence.repo.AttestationCampaignRepository;
import com.bablsoft.accessflow.attestation.internal.persistence.repo.AttestationItemRepository;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.ReviewerEligibilityService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultAttestationReviewServiceTest {

    @Mock AttestationItemRepository itemRepository;
    @Mock AttestationCampaignRepository campaignRepository;
    @Mock AttestationItemStateService itemStateService;
    @Mock ReviewerEligibilityService reviewerEligibilityService;
    @Mock MessageSource messageSource;
    @Mock AttestationSubjectResolver subjectResolver;
    @Mock ApiConnectorLookupService apiConnectorLookupService;
    @Mock ReviewPlanLookupService reviewPlanLookupService;
    @InjectMocks DefaultAttestationReviewService service;

    private final UUID orgId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();
    private final UUID reviewerId = UUID.randomUUID();
    private final UUID subjectId = UUID.randomUUID();
    private final UUID campaignId = UUID.randomUUID();
    private final UUID itemId = UUID.randomUUID();
    private final UUID connectorId = UUID.randomUUID();
    private final UUID planId = UUID.randomUUID();

    private final ReviewerContext reviewer =
            new ReviewerContext(reviewerId, orgId, "REVIEWER",
                SystemRolePermissions.of(UserRoleType.REVIEWER));

    private AttestationItemEntity item(UUID subject) {
        var item = new AttestationItemEntity();
        item.setId(itemId);
        item.setOrganizationId(orgId);
        item.setCampaignId(campaignId);
        item.setDatasourceId(datasourceId);
        item.setSubjectUserId(subject);
        item.setDecision(AttestationItemDecision.PENDING);
        return item;
    }

    private AttestationCampaignEntity openCampaign() {
        var c = new AttestationCampaignEntity();
        c.setId(campaignId);
        c.setOrganizationId(orgId);
        c.setStatus(AttestationCampaignStatus.OPEN);
        return c;
    }

    @BeforeEach
    void passThroughSubjectResolver() {
        lenient().when(subjectResolver.enrich(any(), any())).thenAnswer(inv -> inv.getArgument(1));
    }

    @Test
    void listReturnsEmptyForNonReviewerRole() {
        var page = service.listPendingForReviewer(
                new ReviewerContext(reviewerId, orgId, "ANALYST",
                SystemRolePermissions.of(UserRoleType.ANALYST)), PageRequest.of(0, 20));
        assertThat(page.content()).isEmpty();
        verifyNoInteractions(itemRepository);
    }

    @Test
    void listFiltersSelfSubjectAndIneligible() {
        var mine = item(reviewerId);
        var eligibleItem = item(subjectId);
        eligibleItem.setId(UUID.randomUUID());
        when(itemRepository.findItemsByCampaignStatusAndDecision(eq(orgId),
                eq(AttestationCampaignStatus.OPEN), eq(AttestationItemDecision.PENDING), any()))
                .thenReturn(new PageImpl<>(List.of(mine, eligibleItem)));
        when(reviewerEligibilityService.findEligibleReviewerIds(datasourceId))
                .thenReturn(Optional.of(Set.of(reviewerId)));

        var page = service.listPendingForReviewer(reviewer, PageRequest.of(0, 20));

        assertThat(page.content()).hasSize(1);
        assertThat(page.content().get(0).subjectUserId()).isEqualTo(subjectId);
        verify(subjectResolver).enrich(eq(orgId), any());
    }

    /**
     * Staleness-first ordering (#625) puts the riskiest grants on the reviewer's first page instead
     * of burying them. The tiebreaker matters as much as the sort: without it, rows with equal
     * timestamps can swap between pages and one is never seen.
     */
    @Test
    void listDefaultsToNeverUsedFirstThenLongestIdle() {
        when(itemRepository.findItemsByCampaignStatusAndDecision(eq(orgId),
                eq(AttestationCampaignStatus.OPEN), eq(AttestationItemDecision.PENDING), any()))
                .thenReturn(new PageImpl<>(List.of(), Pageable.ofSize(20), 0));

        service.listPendingForReviewer(reviewer, PageRequest.of(0, 20));

        var captor = org.mockito.ArgumentCaptor.forClass(Pageable.class);
        verify(itemRepository).findItemsByCampaignStatusAndDecision(eq(orgId),
                eq(AttestationCampaignStatus.OPEN), eq(AttestationItemDecision.PENDING),
                captor.capture());
        var orders = captor.getValue().getSort().toList();
        assertThat(orders).hasSize(2);
        assertThat(orders.get(0).getProperty()).isEqualTo("usageLastUsedAt");
        assertThat(orders.get(0).getDirection()).isEqualTo(Sort.Direction.ASC);
        assertThat(orders.get(0).getNullHandling()).isEqualTo(Sort.NullHandling.NULLS_FIRST);
        assertThat(orders.get(1).getProperty()).isEqualTo("id");
    }

    @Test
    void listHonoursAnExplicitSort() {
        when(itemRepository.findItemsByCampaignStatusAndDecision(eq(orgId),
                eq(AttestationCampaignStatus.OPEN), eq(AttestationItemDecision.PENDING), any()))
                .thenReturn(new PageImpl<>(List.of(), Pageable.ofSize(20), 0));

        service.listPendingForReviewer(reviewer,
                PageRequest.of(0, 20, com.bablsoft.accessflow.core.api.SortOrder.asc("createdAt")));

        var captor = org.mockito.ArgumentCaptor.forClass(Pageable.class);
        verify(itemRepository).findItemsByCampaignStatusAndDecision(eq(orgId),
                eq(AttestationCampaignStatus.OPEN), eq(AttestationItemDecision.PENDING),
                captor.capture());
        assertThat(captor.getValue().getSort().toList()).singleElement()
                .satisfies(order -> assertThat(order.getProperty()).isEqualTo("createdAt"));
    }

    @Test
    void certifyDelegatesWhenEligible() {
        when(itemRepository.findById(itemId)).thenReturn(Optional.of(item(subjectId)));
        when(campaignRepository.findById(campaignId)).thenReturn(Optional.of(openCampaign()));
        when(reviewerEligibilityService.findEligibleReviewerIds(datasourceId))
                .thenReturn(Optional.of(Set.of(reviewerId)));
        when(itemStateService.certify(itemId, reviewerId, "ok", AttestationItemCloseReason.REVIEWER))
                .thenReturn(new ItemDecisionOutcome(itemId, AttestationItemDecision.CERTIFIED, false));

        var outcome = service.certify(itemId, reviewer, "ok");

        assertThat(outcome.decision()).isEqualTo(AttestationItemDecision.CERTIFIED);
        verify(itemStateService).certify(itemId, reviewerId, "ok",
                AttestationItemCloseReason.REVIEWER);
    }

    @Test
    void certifyBlockedForSelfReview() {
        when(itemRepository.findById(itemId)).thenReturn(Optional.of(item(reviewerId)));
        when(campaignRepository.findById(campaignId)).thenReturn(Optional.of(openCampaign()));

        assertThatThrownBy(() -> service.certify(itemId, reviewer, "ok"))
                .isInstanceOf(AttestationReviewerNotEligibleException.class);
        verifyNoInteractions(itemStateService);
    }

    @Test
    void certifyRejectedWhenCampaignNotOpen() {
        var closed = openCampaign();
        closed.setStatus(AttestationCampaignStatus.CLOSED);
        when(itemRepository.findById(itemId)).thenReturn(Optional.of(item(subjectId)));
        when(campaignRepository.findById(campaignId)).thenReturn(Optional.of(closed));

        assertThatThrownBy(() -> service.certify(itemId, reviewer, "ok"))
                .isInstanceOf(IllegalAttestationCampaignTransitionException.class);
    }

    @Test
    void certifyRejectedWhenNotInDatasourceScope() {
        when(itemRepository.findById(itemId)).thenReturn(Optional.of(item(subjectId)));
        when(campaignRepository.findById(campaignId)).thenReturn(Optional.of(openCampaign()));
        when(reviewerEligibilityService.findEligibleReviewerIds(datasourceId))
                .thenReturn(Optional.of(Set.of(UUID.randomUUID())));

        assertThatThrownBy(() -> service.certify(itemId, reviewer, "ok"))
                .isInstanceOf(AttestationReviewerNotEligibleException.class);
    }

    @Test
    void adminEligibleWhenNoDatasourceScopedReviewers() {
        var admin = new ReviewerContext(reviewerId, orgId, "ADMIN",
                SystemRolePermissions.of(UserRoleType.ADMIN));
        when(itemRepository.findById(itemId)).thenReturn(Optional.of(item(subjectId)));
        when(campaignRepository.findById(campaignId)).thenReturn(Optional.of(openCampaign()));
        when(reviewerEligibilityService.findEligibleReviewerIds(datasourceId))
                .thenReturn(Optional.empty());
        when(itemStateService.revoke(itemId, reviewerId, "gone", AttestationItemCloseReason.REVIEWER))
                .thenReturn(new ItemDecisionOutcome(itemId, AttestationItemDecision.REVOKED, false));

        var outcome = service.revoke(itemId, admin, "gone");

        assertThat(outcome.decision()).isEqualTo(AttestationItemDecision.REVOKED);
    }

    @Test
    void bulkDecideEvaluatesEachRowIndependently() {
        lenient().when(messageSource.getMessage(anyString(), any(), any())).thenReturn("err");
        var goodId = itemId;
        var missingId = UUID.randomUUID();
        // good row
        when(itemRepository.findById(goodId)).thenReturn(Optional.of(item(subjectId)));
        when(campaignRepository.findById(campaignId)).thenReturn(Optional.of(openCampaign()));
        when(reviewerEligibilityService.findEligibleReviewerIds(datasourceId))
                .thenReturn(Optional.of(Set.of(reviewerId)));
        when(itemStateService.certify(goodId, reviewerId, "c", AttestationItemCloseReason.REVIEWER))
                .thenReturn(new ItemDecisionOutcome(goodId, AttestationItemDecision.CERTIFIED, false));
        // missing row
        when(itemRepository.findById(missingId)).thenReturn(Optional.empty());

        var outcome = service.bulkDecide(List.of(goodId, missingId),
                AttestationItemDecision.CERTIFIED, reviewer, "c");

        assertThat(outcome.rows()).hasSize(2);
        assertThat(outcome.rows().get(0).status()).isEqualTo(RowStatus.SUCCESS);
        assertThat(outcome.rows().get(1).status()).isEqualTo(RowStatus.NOT_FOUND);
    }

    private AttestationItemEntity connectorItem(UUID subject) {
        var item = item(subject);
        item.setDatasourceId(null);
        item.setConnectorId(connectorId);
        return item;
    }

    private void connectorWithPlan(List<ApproverRule> approvers) {
        when(apiConnectorLookupService.findRef(connectorId)).thenReturn(Optional.of(
                new ApiConnectorRef(connectorId, "Billing API", ApiProtocol.REST, planId)));
        when(reviewPlanLookupService.findById(planId)).thenReturn(Optional.of(
                new ReviewPlanSnapshot(planId, orgId, false, true, 1, false, 2, approvers,
                        List.of())));
    }

    private void prepareConnectorDecision(AttestationItemEntity item) {
        when(itemRepository.findById(itemId)).thenReturn(Optional.of(item));
        when(campaignRepository.findById(campaignId)).thenReturn(Optional.of(openCampaign()));
    }

    @Test
    void connectorItemIsReviewableByAPlanApproverMatchedByUserAtAnyStage() {
        prepareConnectorDecision(connectorItem(subjectId));
        connectorWithPlan(List.of(new ApproverRule(UUID.randomUUID(), null, 1),
                new ApproverRule(reviewerId, null, 2)));

        service.certify(itemId, reviewer, "ok");

        verify(itemStateService).certify(itemId, reviewerId, "ok",
                AttestationItemCloseReason.REVIEWER);
        verify(reviewerEligibilityService, never()).findEligibleReviewerIds(any());
    }

    @Test
    void connectorItemIsReviewableByAPlanApproverMatchedByRoleCaseInsensitively() {
        prepareConnectorDecision(connectorItem(subjectId));
        connectorWithPlan(List.of(new ApproverRule(null, "reviewer", 1)));

        service.revoke(itemId, reviewer, "no");

        verify(itemStateService).revoke(itemId, reviewerId, "no",
                AttestationItemCloseReason.REVIEWER);
    }

    @Test
    void connectorItemRejectsAReviewerOutsideThePlanApprovers() {
        prepareConnectorDecision(connectorItem(subjectId));
        connectorWithPlan(List.of(new ApproverRule(UUID.randomUUID(), "ADMIN", 1)));

        assertThatThrownBy(() -> service.certify(itemId, reviewer, null))
                .isInstanceOf(AttestationReviewerNotEligibleException.class);
    }

    @Test
    void connectorItemWithoutAPlanFallsBackToOrgAdmins() {
        prepareConnectorDecision(connectorItem(subjectId));
        when(apiConnectorLookupService.findRef(connectorId)).thenReturn(Optional.of(
                new ApiConnectorRef(connectorId, "Billing API", ApiProtocol.REST, null)));

        assertThatThrownBy(() -> service.certify(itemId, reviewer, null))
                .isInstanceOf(AttestationReviewerNotEligibleException.class);

        var admin = new ReviewerContext(reviewerId, orgId, "ADMIN",
                SystemRolePermissions.of(UserRoleType.ADMIN));
        service.certify(itemId, admin, null);
        verify(itemStateService).certify(itemId, reviewerId, null,
                AttestationItemCloseReason.REVIEWER);
    }

    @Test
    void connectorItemWithAPlanWithoutApproversFallsBackToOrgAdmins() {
        prepareConnectorDecision(connectorItem(subjectId));
        connectorWithPlan(List.of());
        var admin = new ReviewerContext(reviewerId, orgId, "ADMIN",
                SystemRolePermissions.of(UserRoleType.ADMIN));

        service.certify(itemId, admin, null);

        verify(itemStateService).certify(itemId, reviewerId, null,
                AttestationItemCloseReason.REVIEWER);
    }

    @Test
    void connectorItemStillBlocksSelfReviewForAPlanApprover() {
        prepareConnectorDecision(connectorItem(reviewerId));

        assertThatThrownBy(() -> service.certify(itemId, reviewer, null))
                .isInstanceOf(AttestationReviewerNotEligibleException.class);
        verifyNoInteractions(apiConnectorLookupService);
    }

    @Test
    void listResolvesEachConnectorPlanOncePerPage() {
        var first = connectorItem(subjectId);
        var second = connectorItem(UUID.randomUUID());
        second.setId(UUID.randomUUID());
        var foreign = connectorItem(UUID.randomUUID());
        foreign.setId(UUID.randomUUID());
        var otherConnector = UUID.randomUUID();
        foreign.setConnectorId(otherConnector);
        when(itemRepository.findItemsByCampaignStatusAndDecision(eq(orgId),
                eq(AttestationCampaignStatus.OPEN), eq(AttestationItemDecision.PENDING), any()))
                .thenReturn(new PageImpl<>(List.of(first, second, foreign)));
        connectorWithPlan(List.of(new ApproverRule(reviewerId, null, 1)));
        when(apiConnectorLookupService.findRef(otherConnector)).thenReturn(Optional.empty());

        var page = service.listPendingForReviewer(reviewer, PageRequest.of(0, 20));

        assertThat(page.content()).extracting(v -> v.connectorId())
                .containsExactly(connectorId, connectorId);
        verify(apiConnectorLookupService, times(1)).findRef(connectorId);
        verify(reviewPlanLookupService, times(1)).findById(planId);
    }
}
