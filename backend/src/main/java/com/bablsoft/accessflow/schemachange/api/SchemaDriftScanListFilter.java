package com.bablsoft.accessflow.schemachange.api;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Nullable filters for the drift scan listing (#881). A null field means "no restriction"; an id
 * that matches nothing yields an empty page rather than a 404 — a filter value is not a resource.
 * {@code datasourceIds} is set by network zone enforcement (#1535), never by a caller: when present,
 * only scans of those datasources are listed, and an empty set lists none.
 */
public record SchemaDriftScanListFilter(UUID pipelineId, UUID environmentId, Set<UUID> datasourceIds) {

    public SchemaDriftScanListFilter(UUID pipelineId, UUID environmentId) {
        this(pipelineId, environmentId, null);
    }

    public static SchemaDriftScanListFilter unfiltered() {
        return new SchemaDriftScanListFilter(null, null, null);
    }

    /** The same filter, narrowed to the datasources in {@code allowed}. */
    public SchemaDriftScanListFilter restrictedTo(Set<UUID> allowed) {
        return new SchemaDriftScanListFilter(pipelineId, environmentId, narrow(datasourceIds, allowed));
    }

    static Set<UUID> narrow(Set<UUID> current, Set<UUID> allowed) {
        if (current == null) {
            return Set.copyOf(allowed);
        }
        var narrowed = new HashSet<>(current);
        narrowed.retainAll(allowed);
        return Set.copyOf(narrowed);
    }
}
