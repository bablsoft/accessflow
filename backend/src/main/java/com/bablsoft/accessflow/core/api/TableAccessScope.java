package com.bablsoft.accessflow.core.api;

import java.util.List;

/**
 * The table and schema allow/deny lists a statement runs under (#1246), carried on a
 * {@link QueryExecutionRequest} so the proxy can narrow a catalogue listing ({@code SHOW TABLES}) to
 * what the reader may query. {@link #permits} applies the rule the query gates apply —
 * {@link AllowedTables} first, then {@link DeniedTables} — so a listed table is always one the
 * reader could name in a query.
 */
public record TableAccessScope(List<String> allowedSchemas, List<String> allowedTables,
                               List<String> deniedSchemas, List<String> deniedTables) {

    private static final TableAccessScope UNRESTRICTED =
            new TableAccessScope(List.of(), List.of(), List.of(), List.of());

    public TableAccessScope {
        allowedSchemas = AllowedTables.normalize(allowedSchemas);
        allowedTables = AllowedTables.normalize(allowedTables);
        deniedSchemas = DeniedTables.normalize(deniedSchemas);
        deniedTables = DeniedTables.normalize(deniedTables);
    }

    /** A scope with no allow-list and no deny-list: every table is permitted. */
    public static TableAccessScope unrestricted() {
        return UNRESTRICTED;
    }

    public static TableAccessScope of(DatasourceUserPermissionView permission) {
        return new TableAccessScope(permission.allowedSchemas(), permission.allowedTables(),
                permission.deniedSchemas(), permission.deniedTables());
    }

    public boolean isUnrestricted() {
        return allowedSchemas.isEmpty() && allowedTables.isEmpty()
                && deniedSchemas.isEmpty() && deniedTables.isEmpty();
    }

    /**
     * @param reference {@code schema.table} or a bare {@code table}, in any quoting or case
     * @return whether a query naming {@code reference} exactly that way would pass the allow-list
     *         and both deny-lists; {@code false} for a blank reference
     */
    public boolean permits(String reference) {
        var table = AllowedTables.normalizeEntry(reference);
        if (table == null) {
            return false;
        }
        var allowListed = !allowedSchemas.isEmpty() || !allowedTables.isEmpty();
        if (allowListed && AllowedTables.coveringEntry(allowedSchemas, allowedTables, table) == null) {
            return false;
        }
        return DeniedTables.denyingEntry(deniedSchemas, deniedTables, table) == null;
    }
}
