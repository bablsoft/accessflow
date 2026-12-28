package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceRef;
import com.bablsoft.accessflow.core.api.DatasourceScope;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
class DefaultDatasourceLookupService implements DatasourceLookupService {

    private static final Logger log = LoggerFactory.getLogger(DefaultDatasourceLookupService.class);

    private final DatasourceRepository datasourceRepository;

    @Override
    @Transactional(readOnly = true)
    public Optional<DatasourceConnectionDescriptor> findById(UUID datasourceId) {
        return datasourceRepository.findById(datasourceId)
                .map(DefaultDatasourceLookupService::toDescriptor);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<DatasourceRef> findRef(UUID datasourceId) {
        if (datasourceId == null) {
            return Optional.empty();
        }
        return datasourceRepository.findById(datasourceId)
                .map(d -> new DatasourceRef(d.getId(), d.getName(), d.getDbType()));
    }

    @Override
    @Transactional(readOnly = true)
    public List<DatasourceRef> findActiveRefsByOrganization(UUID organizationId) {
        if (organizationId == null) {
            return List.of();
        }
        return datasourceRepository.findAllByOrganization_IdAndActiveTrue(organizationId).stream()
                .map(d -> new DatasourceRef(d.getId(), d.getName(), d.getDbType()))
                .sorted(Comparator.comparing(DatasourceRef::name, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<DatasourceRef> findRefsByAiConfigId(UUID aiConfigId, UUID organizationId) {
        Objects.requireNonNull(organizationId, "organizationId");
        if (aiConfigId == null) {
            return List.of();
        }
        var refs = datasourceRepository.findAllByOrganization_IdAndAiConfigId(organizationId, aiConfigId)
                .stream()
                .map(d -> new DatasourceRef(d.getId(), d.getName(), d.getDbType()))
                .toList();
        if (refs.isEmpty()) {
            warnOfCarriersOutside(aiConfigId, organizationId);
        }
        return refs;
    }

    /**
     * The caller is the delete of the configuration ({@code AiConfigInUseLookupChokepointTest}
     * keeps it the only one), and "no use" lets that delete go ahead. The foreign key then clears
     * the id on the datasources of other organizations that carry it. The caller is never told of
     * them and no audit row names them, so these lines are the only record. Ids only, one line a
     * datasource, so a line can be passed on without naming a third organization.
     */
    private void warnOfCarriersOutside(UUID aiConfigId, UUID organizationId) {
        for (var carrier : datasourceRepository.findScopesByAiConfigIdOutsideOrganization(aiConfigId,
                organizationId)) {
            log.warn("Deleting AI configuration {} of organization {}, which no datasource of that "
                    + "organization uses, sets ai_config_id to NULL on datasource {} of organization {}. "
                    + "Written by the delete's in-use check, before the configuration is deleted.",
                    aiConfigId, organizationId, carrier.id(), carrier.organizationId());
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Integer> countsByAiConfigIds(Set<UUID> aiConfigIds, UUID organizationId) {
        Objects.requireNonNull(organizationId, "organizationId");
        if (aiConfigIds == null || aiConfigIds.isEmpty()) {
            return Map.of();
        }
        var rows = datasourceRepository.countByOrganizationIdAndAiConfigIdIn(organizationId,
                aiConfigIds);
        var counts = new HashMap<UUID, Integer>(rows.size());
        for (var row : rows) {
            var id = (UUID) row[0];
            var count = ((Number) row[1]).intValue();
            counts.put(id, count);
        }
        return counts;
    }

    @Override
    @Transactional(readOnly = true)
    public Set<UUID> findActiveAiAnalysisAiConfigIdsByOrganization(UUID organizationId) {
        if (organizationId == null) {
            return Set.of();
        }
        return Set.copyOf(datasourceRepository
                .findActiveAiAnalysisAiConfigIdsByOrganization(organizationId));
    }

    @Override
    @Transactional(readOnly = true)
    public List<DatasourceConnectionDescriptor> findByCredentialReference(String reference) {
        if (reference == null || reference.isBlank()) {
            return List.of();
        }
        return datasourceRepository.findAllByCredentialReference(reference).stream()
                .map(DefaultDatasourceLookupService::toDescriptor)
                .toList();
    }

    private static DatasourceConnectionDescriptor toDescriptor(DatasourceEntity entity) {
        return DatasourceDescriptorMapper.from(entity);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<DatasourceScope> findScope(UUID datasourceId) {
        if (datasourceId == null) {
            return Optional.empty();
        }
        return datasourceRepository.findScopeById(datasourceId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<DatasourceScope> findScopesByOrganization(UUID organizationId) {
        return datasourceRepository.findScopesByOrganizationId(organizationId);
    }
}
