package com.bablsoft.accessflow.schemachange.internal;

import com.bablsoft.accessflow.deploygov.api.DeploymentEnvironmentLookupService;
import com.bablsoft.accessflow.deploygov.api.DeploymentEnvironmentView;
import com.bablsoft.accessflow.deploygov.api.DeploymentPipelineLookupService;
import com.bablsoft.accessflow.deploygov.api.DeploymentPipelineView;
import com.bablsoft.accessflow.schemachange.internal.persistence.entity.SchemaChangeSetPromotionEntity;
import com.bablsoft.accessflow.schemachange.internal.persistence.entity.SchemaDriftFindingEntity;
import com.bablsoft.accessflow.schemachange.internal.persistence.entity.SchemaDriftScanEntity;
import com.bablsoft.accessflow.schemachange.internal.persistence.repo.SchemaChangeSetPromotionRepository;
import com.bablsoft.accessflow.schemachange.internal.persistence.repo.SchemaDriftFindingRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultSchemaChangeZoneLookupServiceTest {

    @Mock DeploymentEnvironmentLookupService environmentLookupService;
    @Mock DeploymentPipelineLookupService pipelineLookupService;
    @Mock SchemaDriftFindingRepository findingRepository;
    @Mock SchemaChangeSetPromotionRepository promotionRepository;

    private DefaultSchemaChangeZoneLookupService service;

    private final UUID orgId = UUID.randomUUID();
    private final UUID pipelineId = UUID.randomUUID();
    private final UUID environmentId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new DefaultSchemaChangeZoneLookupService(environmentLookupService, pipelineLookupService,
                findingRepository, promotionRepository);
    }

    private void stubEnvironment(UUID boundDatasourceId) {
        when(environmentLookupService.findById(environmentId)).thenReturn(Optional.of(
                new DeploymentEnvironmentView(environmentId, pipelineId, "prod", 20, false, null, null,
                        false, Instant.EPOCH, List.of(), boundDatasourceId, false, null)));
    }

    @Test
    void anEnvironmentResolvesToTheDatasourceItBinds() {
        stubEnvironment(datasourceId);
        when(pipelineLookupService.findPipeline(pipelineId, orgId))
                .thenReturn(Optional.of(mock(DeploymentPipelineView.class)));

        assertThat(service.findEnvironmentDatasources(orgId, environmentId)).contains(Set.of(datasourceId));
    }

    @Test
    void anEnvironmentBindingNoDatasourceTouchesNone() {
        stubEnvironment(null);
        when(pipelineLookupService.findPipeline(pipelineId, orgId))
                .thenReturn(Optional.of(mock(DeploymentPipelineView.class)));

        assertThat(service.findEnvironmentDatasources(orgId, environmentId)).contains(Set.of());
    }

    @Test
    void anEnvironmentOfAnotherOrganizationIsAbsent() {
        stubEnvironment(datasourceId);
        when(pipelineLookupService.findPipeline(pipelineId, orgId)).thenReturn(Optional.empty());

        assertThat(service.findEnvironmentDatasources(orgId, environmentId)).isEmpty();
    }

    @Test
    void anUnknownEnvironmentIsAbsent() {
        when(environmentLookupService.findById(environmentId)).thenReturn(Optional.empty());

        assertThat(service.findEnvironmentDatasources(orgId, environmentId)).isEmpty();
    }

    @Test
    void aFindingResolvesToTheDatasourceOfItsScan() {
        var findingId = UUID.randomUUID();
        var scan = new SchemaDriftScanEntity();
        scan.setDatasourceId(datasourceId);
        var finding = new SchemaDriftFindingEntity();
        finding.setScan(scan);
        when(findingRepository.findByIdAndOrganizationId(findingId, orgId)).thenReturn(Optional.of(finding));

        assertThat(service.findDriftFindingDatasources(orgId, findingId)).contains(Set.of(datasourceId));
    }

    @Test
    void aFindingOutsideTheOrganizationIsAbsent() {
        var findingId = UUID.randomUUID();
        when(findingRepository.findByIdAndOrganizationId(findingId, orgId)).thenReturn(Optional.empty());

        assertThat(service.findDriftFindingDatasources(orgId, findingId)).isEmpty();
    }

    @Test
    void aPromotionResolvesToItsTargetDatasource() {
        var promotionId = UUID.randomUUID();
        var promotion = new SchemaChangeSetPromotionEntity();
        promotion.setDatasourceId(datasourceId);
        when(promotionRepository.findByIdAndOrganizationId(promotionId, orgId)).thenReturn(Optional.of(promotion));

        assertThat(service.findPromotionDatasources(orgId, promotionId)).contains(Set.of(datasourceId));
    }

    @Test
    void aPromotionOutsideTheOrganizationIsAbsent() {
        var promotionId = UUID.randomUUID();
        when(promotionRepository.findByIdAndOrganizationId(promotionId, orgId)).thenReturn(Optional.empty());

        assertThat(service.findPromotionDatasources(orgId, promotionId)).isEmpty();
    }
}
