package com.bablsoft.accessflow.attestation.internal;

import com.bablsoft.accessflow.apigov.api.ApiConnectorAdminService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorLookupService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiConnectorRef;
import com.bablsoft.accessflow.apigov.api.ApiConnectorView;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;

import com.bablsoft.accessflow.attestation.api.AttestationCampaignNotFoundException;
import com.bablsoft.accessflow.attestation.api.AttestationCampaignScope;
import com.bablsoft.accessflow.attestation.api.AttestationCampaignStatus;
import com.bablsoft.accessflow.attestation.api.AttestationItemDecision;
import com.bablsoft.accessflow.attestation.api.AttestationLifecycleService;
import com.bablsoft.accessflow.attestation.api.AttestationPendingDefault;
import com.bablsoft.accessflow.attestation.api.CreateAttestationCampaignCommand;
import com.bablsoft.accessflow.attestation.api.IllegalAttestationCampaignTransitionException;
import com.bablsoft.accessflow.attestation.internal.persistence.entity.AttestationCampaignEntity;
import com.bablsoft.accessflow.attestation.internal.persistence.repo.AttestationCampaignRepository;
import com.bablsoft.accessflow.attestation.internal.persistence.repo.AttestationItemRepository;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.SortOrder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultAttestationCampaignAdminServiceTest {

    @Mock AttestationCampaignRepository campaignRepository;
    @Mock AttestationItemRepository itemRepository;
    @Mock AttestationLifecycleService lifecycleService;
    @Mock DatasourceAdminService datasourceAdminService;
    @Mock AttestationSubjectResolver subjectResolver;
    @Mock ApiConnectorAdminService apiConnectorAdminService;
    @Mock ApiConnectorLookupService apiConnectorLookupService;
    @InjectMocks DefaultAttestationCampaignAdminService service;

    private final UUID orgId = UUID.randomUUID();
    private final UUID creator = UUID.randomUUID();
    private final UUID campaignId = UUID.randomUUID();
    private final Instant open = Instant.parse("2026-07-01T00:00:00Z");
    private final Instant due = Instant.parse("2026-07-08T00:00:00Z");

    private AttestationCampaignEntity scheduledOrgCampaign() {
        var c = new AttestationCampaignEntity();
        c.setId(campaignId);
        c.setOrganizationId(orgId);
        c.setName("Org review");
        c.setScope(AttestationCampaignScope.ORGANIZATION);
        c.setStatus(AttestationCampaignStatus.SCHEDULED);
        c.setPendingDefault(AttestationPendingDefault.KEEP);
        c.setScheduledOpenAt(open);
        c.setDueAt(due);
        c.setCreatedBy(creator);
        return c;
    }

    @Test
    void createsOrganizationCampaign() {
        var cmd = new CreateAttestationCampaignCommand(orgId, creator, "Org review", null,
                AttestationCampaignScope.ORGANIZATION, null, AttestationPendingDefault.KEEP, open, due);
        var view = service.create(cmd);
        assertThat(view.name()).isEqualTo("Org review");
        assertThat(view.status()).isEqualTo(AttestationCampaignStatus.SCHEDULED);
        verify(campaignRepository).save(any(AttestationCampaignEntity.class));
        verify(datasourceAdminService, org.mockito.Mockito.never()).getForAdmin(any(), any());
    }

    @Test
    void listWithoutFilterUsesOrgQuery() {
        when(campaignRepository.findByOrganizationId(eq(orgId), any()))
                .thenReturn(new PageImpl<>(List.of(scheduledOrgCampaign())));
        var page = service.list(orgId, null, PageRequest.of(0, 20));
        assertThat(page.content()).hasSize(1);
    }

    @Test
    void listWithFilterUsesStatusQuery() {
        when(campaignRepository.findByOrganizationIdAndStatus(eq(orgId),
                eq(AttestationCampaignStatus.OPEN), any()))
                .thenReturn(new PageImpl<>(List.of(),
                        org.springframework.data.domain.PageRequest.of(0, 20), 0));
        service.list(orgId, AttestationCampaignStatus.OPEN, PageRequest.of(0, 20));
        verify(campaignRepository).findByOrganizationIdAndStatus(eq(orgId),
                eq(AttestationCampaignStatus.OPEN), any());
    }

    @Test
    void listDefaultsToNewestFirstThenId() {
        assertThat(sortUsedByList(PageRequest.of(0, 20))).isEqualTo(Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id")));
    }

    @Test
    void listKeepsARequestedSort() {
        assertThat(sortUsedByList(PageRequest.of(0, 20, SortOrder.asc("name"))))
                .isEqualTo(Sort.by("name"));
    }

    private Sort sortUsedByList(PageRequest pageRequest) {
        var pageable = ArgumentCaptor.forClass(Pageable.class);
        when(campaignRepository.findByOrganizationId(eq(orgId), pageable.capture())).thenReturn(Page.empty(Pageable.ofSize(1)));
        service.list(orgId, null, pageRequest);
        return pageable.getValue().getSort();
    }

    @Test
    void listWithStatusFilterDefaultsToNewestFirstThenId() {
        var pageable = ArgumentCaptor.forClass(Pageable.class);
        when(campaignRepository.findByOrganizationIdAndStatus(eq(orgId),
                eq(AttestationCampaignStatus.OPEN), pageable.capture()))
                .thenReturn(Page.empty(Pageable.ofSize(1)));

        service.list(orgId, AttestationCampaignStatus.OPEN, PageRequest.of(0, 20));

        assertThat(pageable.getValue().getSort())
                .isEqualTo(Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id")));
    }

    @Test
    void listItemsDefaultsToNeverUsedFirstThenLongestIdleThenId() {
        assertThat(sortUsedByListItems(PageRequest.of(0, 20))).isEqualTo(Sort.by(
                new Sort.Order(Sort.Direction.ASC, "usageLastUsedAt", Sort.NullHandling.NULLS_FIRST),
                Sort.Order.asc("id")));
    }

    @Test
    void listItemsKeepsARequestedSort() {
        assertThat(sortUsedByListItems(PageRequest.of(0, 20, SortOrder.asc("createdAt"))))
                .isEqualTo(Sort.by("createdAt"));
    }

    private Sort sortUsedByListItems(PageRequest pageRequest) {
        when(campaignRepository.findByIdAndOrganizationId(campaignId, orgId))
                .thenReturn(Optional.of(scheduledOrgCampaign()));
        var pageable = ArgumentCaptor.forClass(Pageable.class);
        when(itemRepository.findByCampaignId(eq(campaignId), pageable.capture())).thenReturn(Page.empty(Pageable.ofSize(1)));
        service.listItems(campaignId, orgId, pageRequest);
        return pageable.getValue().getSort();
    }

    @Test
    void getReturnsViewWithCounts() {
        when(campaignRepository.findByIdAndOrganizationId(campaignId, orgId))
                .thenReturn(Optional.of(scheduledOrgCampaign()));
        when(itemRepository.countByCampaignIdAndDecision(campaignId, AttestationItemDecision.PENDING))
                .thenReturn(2L);
        when(itemRepository.countByCampaignIdAndDecision(campaignId,
                AttestationItemDecision.CERTIFIED)).thenReturn(3L);
        when(itemRepository.countByCampaignIdAndDecision(campaignId, AttestationItemDecision.REVOKED))
                .thenReturn(1L);
        var view = service.get(campaignId, orgId);
        assertThat(view.pendingItems()).isEqualTo(2);
        assertThat(view.certifiedItems()).isEqualTo(3);
        assertThat(view.revokedItems()).isEqualTo(1);
    }

    @Test
    void listItemsResolvesSubjectsThroughTheResolver() {
        when(campaignRepository.findByIdAndOrganizationId(campaignId, orgId))
                .thenReturn(Optional.of(scheduledOrgCampaign()));
        var item = new com.bablsoft.accessflow.attestation.internal.persistence.entity.AttestationItemEntity();
        item.setId(UUID.randomUUID());
        item.setCampaignId(campaignId);
        item.setOrganizationId(orgId);
        item.setSubjectUserId(UUID.randomUUID());
        item.setDecision(AttestationItemDecision.PENDING);
        when(itemRepository.findByCampaignId(eq(campaignId), any()))
                .thenReturn(new PageImpl<>(List.of(item),
                        org.springframework.data.domain.PageRequest.of(0, 20), 1));
        when(subjectResolver.enrich(eq(orgId), any())).thenAnswer(inv -> {
            List<com.bablsoft.accessflow.attestation.api.AttestationItemView> views = inv.getArgument(1);
            return views.stream().map(v -> v.withSubject(
                    com.bablsoft.accessflow.core.api.PrincipalType.SERVICE_ACCOUNT, "owner@example.com", "Owner"))
                    .toList();
        });

        var page = service.listItems(campaignId, orgId, PageRequest.of(0, 20));

        assertThat(page.totalElements()).isEqualTo(1);
        assertThat(page.content()).singleElement().satisfies(v -> {
            assertThat(v.subjectPrincipalType())
                    .isEqualTo(com.bablsoft.accessflow.core.api.PrincipalType.SERVICE_ACCOUNT);
            assertThat(v.subjectOwnerEmail()).isEqualTo("owner@example.com");
        });
    }

    @Test
    void getThrowsWhenMissing() {
        when(campaignRepository.findByIdAndOrganizationId(campaignId, orgId))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.get(campaignId, orgId))
                .isInstanceOf(AttestationCampaignNotFoundException.class);
    }

    @Test
    void cancelTransitionsScheduledToCancelled() {
        var c = scheduledOrgCampaign();
        when(campaignRepository.findByIdForUpdate(campaignId)).thenReturn(Optional.of(c));
        service.cancel(campaignId, orgId);
        assertThat(c.getStatus()).isEqualTo(AttestationCampaignStatus.CANCELLED);
    }

    @Test
    void cancelRejectsNonScheduled() {
        var c = scheduledOrgCampaign();
        c.setStatus(AttestationCampaignStatus.OPEN);
        when(campaignRepository.findByIdForUpdate(campaignId)).thenReturn(Optional.of(c));
        assertThatThrownBy(() -> service.cancel(campaignId, orgId))
                .isInstanceOf(IllegalAttestationCampaignTransitionException.class);
    }

    @Test
    void cancelRejectsCrossOrg() {
        var c = scheduledOrgCampaign();
        when(campaignRepository.findByIdForUpdate(campaignId)).thenReturn(Optional.of(c));
        assertThatThrownBy(() -> service.cancel(campaignId, UUID.randomUUID()))
                .isInstanceOf(AttestationCampaignNotFoundException.class);
    }

    @Test
    void openNowDelegatesToLifecycleThenReads() {
        when(campaignRepository.findByIdAndOrganizationId(campaignId, orgId))
                .thenReturn(Optional.of(scheduledOrgCampaign()));
        service.openNow(campaignId, orgId);
        verify(lifecycleService).openCampaign(campaignId);
    }

    @Test
    void createsConnectorCampaignAfterValidatingTheConnectorInTheOrganization() {
        var connectorId = UUID.randomUUID();
        var connector = org.mockito.Mockito.mock(ApiConnectorView.class);
        when(connector.name()).thenReturn("Billing API");
        when(apiConnectorAdminService.getForAdmin(connectorId, orgId)).thenReturn(connector);
        var cmd = new CreateAttestationCampaignCommand(orgId, creator, "Billing review", null,
                AttestationCampaignScope.CONNECTOR, null, AttestationPendingDefault.KEEP, open, due,
                connectorId);

        var view = service.create(cmd);

        assertThat(view.connectorId()).isEqualTo(connectorId);
        assertThat(view.connectorName()).isEqualTo("Billing API");
        assertThat(view.datasourceId()).isNull();
        var saved = org.mockito.ArgumentCaptor.forClass(AttestationCampaignEntity.class);
        verify(campaignRepository).save(saved.capture());
        assertThat(saved.getValue().getConnectorId()).isEqualTo(connectorId);
    }

    @Test
    void createConnectorCampaignPropagatesAForeignConnectorAsNotFound() {
        var connectorId = UUID.randomUUID();
        when(apiConnectorAdminService.getForAdmin(connectorId, orgId))
                .thenThrow(new ApiConnectorNotFoundException(connectorId));
        var cmd = new CreateAttestationCampaignCommand(orgId, creator, "Billing review", null,
                AttestationCampaignScope.CONNECTOR, null, AttestationPendingDefault.KEEP, open, due,
                connectorId);

        assertThatThrownBy(() -> service.create(cmd))
                .isInstanceOf(ApiConnectorNotFoundException.class);
        verify(campaignRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void getResolvesTheConnectorNameAndFallsBackToTheIdWhenItIsGone() {
        var connectorId = UUID.randomUUID();
        var campaign = scheduledOrgCampaign();
        campaign.setScope(AttestationCampaignScope.CONNECTOR);
        campaign.setConnectorId(connectorId);
        when(campaignRepository.findByIdAndOrganizationId(campaignId, orgId))
                .thenReturn(Optional.of(campaign));
        when(apiConnectorLookupService.findRef(connectorId)).thenReturn(Optional.of(
                new ApiConnectorRef(connectorId, "Billing API", ApiProtocol.REST, null)));

        assertThat(service.get(campaignId, orgId).connectorName()).isEqualTo("Billing API");

        when(apiConnectorLookupService.findRef(connectorId)).thenReturn(Optional.empty());
        assertThat(service.get(campaignId, orgId).connectorName())
                .isEqualTo(connectorId.toString());
        verify(apiConnectorAdminService, org.mockito.Mockito.never()).getForAdmin(any(), any());
    }
}
