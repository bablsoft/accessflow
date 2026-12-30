package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.CreateOrganizationCommand;
import com.bablsoft.accessflow.core.api.OrganizationNotFoundException;
import com.bablsoft.accessflow.core.api.OrganizationProvisioningService;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.SortOrder;
import com.bablsoft.accessflow.core.api.UpdateOrganizationCommand;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultOrganizationAdminServiceTest {

    @Mock OrganizationRepository organizationRepository;
    @Mock OrganizationProvisioningService provisioningService;
    @Mock OrganizationUsageCounter usageCounter;

    private final Clock clock = Clock.fixed(Instant.parse("2026-06-18T12:00:00Z"), ZoneOffset.UTC);
    private final UUID orgId = UUID.randomUUID();

    private DefaultOrganizationAdminService service() {
        return new DefaultOrganizationAdminService(organizationRepository, provisioningService,
                usageCounter, clock);
    }

    private OrganizationEntity org() {
        var e = new OrganizationEntity();
        e.setId(orgId);
        e.setName("Acme");
        e.setSlug("acme");
        e.setMaxDatasources(10);
        return e;
    }

    @Test
    void listMapsToViews() {
        when(organizationRepository.findAll(any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(org())));

        var page = service().list(PageRequest.of(0, 20));

        assertThat(page.content()).hasSize(1);
        assertThat(page.content().get(0).name()).isEqualTo("Acme");
        assertThat(page.content().get(0).maxDatasources()).isEqualTo(10);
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
        when(organizationRepository.findAll(pageable.capture())).thenReturn(Page.empty(Pageable.ofSize(1)));
        service().list(pageRequest);
        return pageable.getValue().getSort();
    }

    @Test
    void getThrowsWhenMissing() {
        when(organizationRepository.findById(orgId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service().get(orgId)).isInstanceOf(OrganizationNotFoundException.class);
    }

    @Test
    void createDelegatesSlugAndAppliesQuotas() {
        when(provisioningService.create("Acme", "acme")).thenReturn(orgId);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org()));

        var result = service().create(new CreateOrganizationCommand("Acme", "acme", 20, 50, 1000));

        assertThat(result.maxDatasources()).isEqualTo(20);
        assertThat(result.maxUsers()).isEqualTo(50);
        assertThat(result.maxQueriesPerDay()).isEqualTo(1000);
    }

    @Test
    void updateAppliesNonNullFieldsOnly() {
        var entity = org();
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(entity));

        var result = service().update(orgId, new UpdateOrganizationCommand("Renamed", null, 99, null, null, null, null, null));

        assertThat(result.name()).isEqualTo("Renamed");
        assertThat(result.maxDatasources()).isEqualTo(10); // unchanged (null skip)
        assertThat(result.maxUsers()).isEqualTo(99);
        assertThat(result.governsApis()).isFalse();        // unchanged (null skip)
        assertThat(result.governsDeployments()).isFalse(); // unchanged (null skip)
        assertThat(result.offersAccessRequests()).isTrue();   // unchanged (entity default)
        assertThat(result.offersErasureRequests()).isTrue();  // unchanged (entity default)
        assertThat(entity.getUpdatedAt()).isEqualTo(clock.instant());
    }

    @Test
    void updateAppliesGovernanceDomainsIndependently() {
        var entity = org();
        entity.setGovernsApis(true);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(entity));

        // Asymmetric on purpose: false-vs-true and set-vs-skip both have to survive, so a
        // transposed pair in toView() or a dropped setter cannot pass.
        var result = service().update(orgId,
                new UpdateOrganizationCommand(null, null, null, null, false, true, null, null));

        assertThat(result.governsApis()).isFalse();
        assertThat(result.governsDeployments()).isTrue();
        assertThat(entity.isGovernsApis()).isFalse();
        assertThat(entity.isGovernsDeployments()).isTrue();
    }

    @Test
    void newOrganizationOffersBothSelfServiceSurfacesByDefault() {
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org()));

        var result = service().get(orgId);

        assertThat(result.offersAccessRequests()).isTrue();
        assertThat(result.offersErasureRequests()).isTrue();
    }

    @Test
    void updateAppliesSelfServiceSurfacesIndependently() {
        var entity = org();
        entity.setOffersErasureRequests(false);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(entity));

        // Asymmetric on purpose, as above: one flag flips off, the other flips back on.
        var result = service().update(orgId,
                new UpdateOrganizationCommand(null, null, null, null, null, null, false, true));

        assertThat(result.offersAccessRequests()).isFalse();
        assertThat(result.offersErasureRequests()).isTrue();
        assertThat(entity.isOffersAccessRequests()).isFalse();
        assertThat(entity.isOffersErasureRequests()).isTrue();
        assertThat(entity.isGovernsApis()).isFalse(); // untouched (null skip)
    }

    @Test
    void setDisabledFlips() {
        var entity = org();
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(entity));

        var result = service().setDisabled(orgId, true);

        assertThat(result.disabled()).isTrue();
        assertThat(entity.isDisabled()).isTrue();
    }

    @Test
    void getUsageAssemblesCounts() {
        var entity = org();
        entity.setMaxUsers(50);
        entity.setMaxQueriesPerDay(1000);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(entity));
        when(usageCounter.datasourceCount(orgId)).thenReturn(3L);
        when(usageCounter.activeUserCount(orgId)).thenReturn(7L);
        when(usageCounter.queriesLast24h(orgId)).thenReturn(42L);

        var usage = service().getUsage(orgId);

        assertThat(usage.datasourceCount()).isEqualTo(3L);
        assertThat(usage.maxDatasources()).isEqualTo(10);
        assertThat(usage.userCount()).isEqualTo(7L);
        assertThat(usage.maxUsers()).isEqualTo(50);
        assertThat(usage.queriesLast24h()).isEqualTo(42L);
        assertThat(usage.maxQueriesPerDay()).isEqualTo(1000);
    }
}
