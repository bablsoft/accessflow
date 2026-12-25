package com.bablsoft.accessflow.core.api;

import java.util.List;
import java.util.UUID;

/**
 * The directives a datasource's enabled data-lifecycle policies add to <em>every</em> execution
 * against it, whoever runs it: read-time pseudonymization masks, the soft-delete read filter and
 * the soft-delete rewrite. Declared here so that every execution path can resolve them — the
 * {@code proxy} module cannot depend on {@code lifecycle}, which implements this.
 *
 * <p>A path that runs a statement on a user's behalf and skips these returns pseudonymized values
 * in the clear, shows soft-deleted rows and hard-deletes where the policy asks for a marker.
 */
public interface DataLifecycleDirectiveService {

    /** One mask per target column of each enabled {@code PSEUDONYMIZE} policy. */
    List<ColumnMaskDirective> resolveColumnMasks(UUID organizationId, UUID datasourceId);

    /**
     * Read-side soft-delete filters: an {@code IS_NULL} predicate on each enabled {@code SOFT_DELETE}
     * policy's marker column, so soft-deleted rows are invisible to SELECT/UPDATE/DELETE.
     */
    List<RowSecurityDirective> resolveSoftDeleteFilters(UUID organizationId, UUID datasourceId);

    /**
     * Write-side soft-delete rewrite signals: each enabled {@code SOFT_DELETE} policy turns a
     * {@code DELETE} against its table into an {@code UPDATE … SET marker = CURRENT_TIMESTAMP}.
     */
    List<SoftDeleteDirective> resolveSoftDeletes(UUID organizationId, UUID datasourceId);
}
