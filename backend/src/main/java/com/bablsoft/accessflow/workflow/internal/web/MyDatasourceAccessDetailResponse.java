package com.bablsoft.accessflow.workflow.internal.web;

import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.workflow.api.MyDatasourceAccessDetail;
import com.bablsoft.accessflow.workflow.internal.web.MyDatasourceAccessResponse.SourceResponse;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The caller's own access on one datasource (#1448). Shown to non-admins: it names masked columns and
 * row-filtered tables and says nothing about the policies behind them.
 */
record MyDatasourceAccessDetailResponse(
        UUID datasourceId,
        String name,
        DbType dbType,
        boolean canRead,
        boolean canWrite,
        boolean canDdl,
        boolean canBreakGlass,
        Instant expiresAt,
        boolean jitRequestable,
        List<SourceResponse> sources,
        ScopeResponse allowedSchemas,
        ScopeResponse allowedTables,
        List<EntryResponse> deniedSchemas,
        List<EntryResponse> deniedTables,
        List<EntryResponse> deniedColumns,
        List<EntryResponse> restrictedColumns,
        List<EntryResponse> deniedShapes,
        LimitResponse rowCap,
        LimitResponse bytesScannedLimit,
        List<TableRowLimitResponse> tableRowLimits,
        List<String> maskedColumns,
        List<String> rowFilteredTables) {

    record EntryResponse(String value, List<Integer> sourceIndexes) {
    }

    record ScopeResponse(boolean unrestricted, List<EntryResponse> entries) {
    }

    record LimitResponse(long value, List<Integer> sourceIndexes) {
    }

    record TableRowLimitResponse(String schema, String table, int maxRows) {
    }

    static MyDatasourceAccessDetailResponse from(MyDatasourceAccessDetail d) {
        var a = d.access();
        return new MyDatasourceAccessDetailResponse(a.datasourceId(), a.name(), a.dbType(),
                a.canRead(), a.canWrite(), a.canDdl(), a.canBreakGlass(), a.expiresAt(),
                a.jitRequestable(), SourceResponse.from(a.sources()),
                scope(d.allowedSchemas()), scope(d.allowedTables()),
                entries(d.deniedSchemas()), entries(d.deniedTables()), entries(d.deniedColumns()),
                entries(d.restrictedColumns()), entries(d.deniedShapes()),
                limit(d.rowCap()), limit(d.bytesScannedLimit()),
                d.tableRowLimits().stream()
                        .map(l -> new TableRowLimitResponse(l.schema(), l.table(), l.maxRows()))
                        .toList(),
                d.maskedColumns(), d.rowFilteredTables());
    }

    private static ScopeResponse scope(MyDatasourceAccessDetail.Scope scope) {
        return new ScopeResponse(scope.unrestricted(), entries(scope.entries()));
    }

    private static List<EntryResponse> entries(List<MyDatasourceAccessDetail.Entry> entries) {
        return entries.stream().map(e -> new EntryResponse(e.value(), e.sourceIndexes())).toList();
    }

    private static LimitResponse limit(MyDatasourceAccessDetail.Limit limit) {
        return limit == null ? null : new LimitResponse(limit.value(), limit.sourceIndexes());
    }
}
