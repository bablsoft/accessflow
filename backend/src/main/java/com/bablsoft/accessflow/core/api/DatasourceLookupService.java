package com.bablsoft.accessflow.core.api;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface DatasourceLookupService {

    Optional<DatasourceConnectionDescriptor> findById(UUID datasourceId);

    /** @return the id + name of a single datasource, or empty when it does not exist. */
    Optional<DatasourceRef> findRef(UUID datasourceId);

    /**
     * @return id + name references to every <em>active</em> datasource in the organization,
     * ordered by name. Unlike the per-user datasource list this is not scoped to existing
     * permissions — the access (JIT) module uses it to let any user pick a datasource to request
     * access to. Carries no connection details.
     */
    List<DatasourceRef> findActiveRefsByOrganization(UUID organizationId);

    /**
     * @return references to every datasource (any state) of the organization whose
     * {@code ai_config_id} equals the supplied value. Used by the AI module to surface "in use"
     * details in delete errors. {@code organizationId} is the organization the configuration
     * belongs to. The foreign key on {@code ai_config_id} does not compare organizations, so a
     * datasource of another one can carry the id: it is not a use of the configuration, and its id
     * and name are never returned. For the delete of the configuration only
     * ({@code AiConfigInUseLookupChokepointTest} keeps it the one caller): an empty answer lets
     * that delete go ahead, which clears the id on such a datasource, so the implementation then
     * writes a warning to the server log for each one. Nothing else records that it carried the id.
     * @throws NullPointerException when {@code organizationId} is null: a missing organization must
     * not read as "not in use"
     */
    List<DatasourceRef> findRefsByAiConfigId(UUID aiConfigId, UUID organizationId);

    /**
     * @return how many datasources of the organization currently reference each AI config id in
     * the input. Datasource state filter: any state — admins should see the full picture in the
     * list view. Scoped to the configurations' organization, and as strict about a null one, as
     * {@link #findRefsByAiConfigId}.
     */
    Map<UUID, Integer> countsByAiConfigIds(Set<UUID> aiConfigIds, UUID organizationId);

    /**
     * @return distinct {@code ai_config_id}s referenced by the organization's active datasources
     * with {@code ai_analysis_enabled = true}. Used by the AI module to compute the
     * "AI configured for this org" setup-progress signal.
     */
    Set<UUID> findActiveAiAnalysisAiConfigIdsByOrganization(UUID organizationId);

    /**
     * @return descriptors of every datasource whose stored credential columns (password,
     * read-replica password, api key) equal the given external secret reference (AF-448).
     * Used by the audit module to attribute context-less engine-lane resolves to their owning
     * datasource(s) and organization.
     */
    List<DatasourceConnectionDescriptor> findByCredentialReference(String reference);

    /** @return the datasource's organization and environment, or empty when it does not exist (#1423). */
    Optional<DatasourceScope> findScope(UUID datasourceId);

    /** @return the organization and environment of every datasource (any state) of the organization (#1423). */
    List<DatasourceScope> findScopesByOrganization(UUID organizationId);
}
