package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.OrganizationSurfaces;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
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
    void surfacesReadsTheOrganizationRowOnce() {
        var orgId = UUID.randomUUID();
        // Asymmetric on purpose — a transposed pair would not pass.
        var surfaces = new OrganizationSurfaces(true, false, false, true);
        when(organizationRepository.findSurfacesById(orgId)).thenReturn(Optional.of(surfaces));

        assertThat(service.surfaces(orgId)).isEqualTo(surfaces);
    }

    @Test
    void surfacesOfAMissingOrganizationAreNone() {
        var orgId = UUID.randomUUID();
        when(organizationRepository.findSurfacesById(orgId)).thenReturn(Optional.empty());

        assertThat(service.surfaces(orgId)).isEqualTo(OrganizationSurfaces.NONE);
    }
}
