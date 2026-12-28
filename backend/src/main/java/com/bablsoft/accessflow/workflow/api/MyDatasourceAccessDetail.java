package com.bablsoft.accessflow.workflow.api;

import java.util.List;

/**
 * The reader's access on one datasource with its scope (#1448). A deliberate projection of
 * {@link EffectivePermissionExplanation}: it has no component for a policy or grant id, a masking
 * strategy, a row-security predicate, the reason a policy matches, or anybody's email, so none of them
 * can reach a non-admin. Do not add one.
 *
 * @param bytesScannedLimit {@code null} when no grant sets one
 * @param maskedColumns     names only: masking policies that apply to the reader and retention masks,
 *                          for the whole datasource; {@code restrictedColumns} are masked as well
 * @param rowFilteredTables names only: row-security policies that apply to the reader and soft-delete
 *                          filters, for the whole datasource
 */
public record MyDatasourceAccessDetail(
        MyDatasourceAccess access,
        Scope allowedSchemas,
        Scope allowedTables,
        List<Entry> deniedSchemas,
        List<Entry> deniedTables,
        List<Entry> deniedColumns,
        List<Entry> restrictedColumns,
        List<Entry> deniedShapes,
        Limit rowCap,
        Limit bytesScannedLimit,
        List<TableRowLimit> tableRowLimits,
        List<String> maskedColumns,
        List<String> rowFilteredTables) {

    /** A value and the positions in {@link MyDatasourceAccess#sources()} of the grants it comes from. */
    public record Entry(String value, List<Integer> sourceIndexes) {
        public Entry {
            sourceIndexes = List.copyOf(sourceIndexes);
        }
    }

    /** An allow-list; {@code unrestricted} when everything is allowed. */
    public record Scope(boolean unrestricted, List<Entry> entries) {
        public Scope {
            entries = List.copyOf(entries);
        }
    }

    /** A limit; no {@code sourceIndexes} when it comes from the datasource or the deployment. */
    public record Limit(long value, List<Integer> sourceIndexes) {
        public Limit {
            sourceIndexes = List.copyOf(sourceIndexes);
        }
    }

    /** {@code schema} is {@code null} for a limit that names only the table. */
    public record TableRowLimit(String schema, String table, int maxRows) {
    }

    public MyDatasourceAccessDetail {
        deniedSchemas = List.copyOf(deniedSchemas);
        deniedTables = List.copyOf(deniedTables);
        deniedColumns = List.copyOf(deniedColumns);
        restrictedColumns = List.copyOf(restrictedColumns);
        deniedShapes = List.copyOf(deniedShapes);
        tableRowLimits = List.copyOf(tableRowLimits);
        maskedColumns = List.copyOf(maskedColumns);
        rowFilteredTables = List.copyOf(rowFilteredTables);
    }
}
