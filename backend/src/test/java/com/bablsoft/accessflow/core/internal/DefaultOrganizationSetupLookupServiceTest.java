package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultOrganizationSetupLookupServiceTest {

    @Mock DatasourceRepository datasourceRepository;
    @Mock ReviewPlanRepository reviewPlanRepository;
    @Mock OrganizationRepository organizationRepository;
    @InjectMocks DefaultOrganizationSetupLookupService service;

    @Test
    void hasAnyDatasourceDelegatesToRepository() {
        var orgId = UUID.randomUUID();
        when(datasourceRepository.existsByOrganization_Id(orgId)).thenReturn(true);

        assertThat(service.hasAnyDatasource(orgId)).isTrue();
    }

    @Test
    void hasAnyDatasourceReturnsFalseWhenNone() {
        var orgId = UUID.randomUUID();
        when(datasourceRepository.existsByOrganization_Id(orgId)).thenReturn(false);

        assertThat(service.hasAnyDatasource(orgId)).isFalse();
    }

    @Test
    void hasAnyReviewPlanDelegatesToRepository() {
        var orgId = UUID.randomUUID();
        when(reviewPlanRepository.existsByOrganization_Id(orgId)).thenReturn(true);

        assertThat(service.hasAnyReviewPlan(orgId)).isTrue();
    }

    @Test
    void hasAnyReviewPlanReturnsFalseWhenNone() {
        var orgId = UUID.randomUUID();
        when(reviewPlanRepository.existsByOrganization_Id(orgId)).thenReturn(false);

        assertThat(service.hasAnyReviewPlan(orgId)).isFalse();
    }

    @Test
    void governsApisDelegatesToRepository() {
        var orgId = UUID.randomUUID();
        when(organizationRepository.existsByIdAndGovernsApisTrue(orgId)).thenReturn(true);

        assertThat(service.governsApis(orgId)).isTrue();
    }

    @Test
    void governsApisReturnsFalseWhenFlagUnset() {
        var orgId = UUID.randomUUID();
        when(organizationRepository.existsByIdAndGovernsApisTrue(orgId)).thenReturn(false);

        assertThat(service.governsApis(orgId)).isFalse();
    }

    @Test
    void governsDeploymentsDelegatesToRepository() {
        var orgId = UUID.randomUUID();
        when(organizationRepository.existsByIdAndGovernsDeploymentsTrue(orgId)).thenReturn(true);

        assertThat(service.governsDeployments(orgId)).isTrue();
    }

    @Test
    void governsDeploymentsReturnsFalseWhenFlagUnset() {
        var orgId = UUID.randomUUID();
        when(organizationRepository.existsByIdAndGovernsDeploymentsTrue(orgId)).thenReturn(false);

        assertThat(service.governsDeployments(orgId)).isFalse();
    }

    @Test
    void offersAccessRequestsDelegatesToRepository() {
        var orgId = UUID.randomUUID();
        when(organizationRepository.existsByIdAndOffersAccessRequestsTrue(orgId)).thenReturn(true);

        assertThat(service.offersAccessRequests(orgId)).isTrue();
    }

    @Test
    void offersAccessRequestsReturnsFalseWhenFlagUnset() {
        var orgId = UUID.randomUUID();
        when(organizationRepository.existsByIdAndOffersAccessRequestsTrue(orgId)).thenReturn(false);

        assertThat(service.offersAccessRequests(orgId)).isFalse();
    }

    @Test
    void offersErasureRequestsDelegatesToRepository() {
        var orgId = UUID.randomUUID();
        when(organizationRepository.existsByIdAndOffersErasureRequestsTrue(orgId)).thenReturn(true);

        assertThat(service.offersErasureRequests(orgId)).isTrue();
    }

    @Test
    void offersErasureRequestsReturnsFalseWhenFlagUnset() {
        var orgId = UUID.randomUUID();
        when(organizationRepository.existsByIdAndOffersErasureRequestsTrue(orgId)).thenReturn(false);

        assertThat(service.offersErasureRequests(orgId)).isFalse();
    }
}
