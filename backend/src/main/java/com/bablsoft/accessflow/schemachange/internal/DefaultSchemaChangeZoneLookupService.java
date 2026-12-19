package com.bablsoft.accessflow.schemachange.internal;

import com.bablsoft.accessflow.deploygov.api.DeploymentEnvironmentLookupService;
import com.bablsoft.accessflow.deploygov.api.DeploymentPipelineLookupService;
import com.bablsoft.accessflow.schemachange.api.SchemaChangeZoneLookupService;
import com.bablsoft.accessflow.schemachange.internal.persistence.repo.SchemaChangeSetPromotionRepository;
import com.bablsoft.accessflow.schemachange.internal.persistence.repo.SchemaDriftFindingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class DefaultSchemaChangeZoneLookupService implements SchemaChangeZoneLookupService {

    private final DeploymentEnvironmentLookupService environmentLookupService;
    private final DeploymentPipelineLookupService pipelineLookupService;
    private final SchemaDriftFindingRepository findingRepository;
    private final SchemaChangeSetPromotionRepository promotionRepository;

    @Override
    public Optional<Set<UUID>> findEnvironmentDatasources(UUID organizationId, UUID environmentId) {
        // The environment lookup is not organization-scoped; its pipeline is.
        return environmentLookupService.findById(environmentId)
                .filter(environment -> pipelineLookupService
                        .findPipeline(environment.pipelineId(), organizationId).isPresent())
                .map(environment -> environment.datasourceId() == null
                        ? Set.<UUID>of()
                        : Set.of(environment.datasourceId()));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Set<UUID>> findDriftFindingDatasources(UUID organizationId, UUID findingId) {
        return findingRepository.findByIdAndOrganizationId(findingId, organizationId)
                .map(finding -> Set.of(finding.getScan().getDatasourceId()));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Set<UUID>> findPromotionDatasources(UUID organizationId, UUID promotionId) {
        return promotionRepository.findByIdAndOrganizationId(promotionId, organizationId)
                .map(promotion -> Set.of(promotion.getDatasourceId()));
    }
}
