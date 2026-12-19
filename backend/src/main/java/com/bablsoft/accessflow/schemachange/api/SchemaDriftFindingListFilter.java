package com.bablsoft.accessflow.schemachange.api;

import java.util.Set;
import java.util.UUID;

/**
 * Nullable filters for the drift finding worklist (#881). A null field means "no restriction"; an id
 * that matches nothing yields an empty page rather than a 404 — a filter value is not a resource.
 * {@code datasourceIds} is set by network zone enforcement (#1535), never by a caller: when present,
 * only findings whose scan ran against one of those datasources are listed, and an empty set lists
 * none.
 */
public record SchemaDriftFindingListFilter(UUID pipelineId, UUID environmentId,
                                           SchemaDriftFindingStatus status, Set<UUID> datasourceIds) {

    public SchemaDriftFindingListFilter(UUID pipelineId, UUID environmentId, SchemaDriftFindingStatus status) {
        this(pipelineId, environmentId, status, null);
    }

    public static SchemaDriftFindingListFilter unfiltered() {
        return new SchemaDriftFindingListFilter(null, null, null, null);
    }

    /** The same filter, narrowed to the datasources in {@code allowed}. */
    public SchemaDriftFindingListFilter restrictedTo(Set<UUID> allowed) {
        return new SchemaDriftFindingListFilter(pipelineId, environmentId, status,
                SchemaDriftScanListFilter.narrow(datasourceIds, allowed));
    }
}
