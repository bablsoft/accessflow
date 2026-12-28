package com.bablsoft.accessflow.workflow.internal.web;

import com.bablsoft.accessflow.core.api.DatasourcePermissionSourceKind;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.workflow.api.MyAccessSource;
import com.bablsoft.accessflow.workflow.api.MyDatasourceAccess;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** One datasource of {@link MyAccessOverviewResponse}. */
record MyDatasourceAccessResponse(UUID datasourceId, String name, DbType dbType, boolean canRead,
                                  boolean canWrite, boolean canDdl, boolean canBreakGlass,
                                  Instant expiresAt, boolean jitRequestable,
                                  List<SourceResponse> sources) {

    record SourceResponse(DatasourcePermissionSourceKind kind, String groupName, boolean canRead,
                          boolean canWrite, boolean canDdl, boolean canBreakGlass, Instant expiresAt,
                          UUID accessRequestId) {

        static List<SourceResponse> from(List<MyAccessSource> sources) {
            return sources.stream().map(s -> new SourceResponse(s.kind(), s.groupName(), s.canRead(),
                    s.canWrite(), s.canDdl(), s.canBreakGlass(), s.expiresAt(), s.accessRequestId()))
                    .toList();
        }
    }

    static MyDatasourceAccessResponse from(MyDatasourceAccess a) {
        return new MyDatasourceAccessResponse(a.datasourceId(), a.name(), a.dbType(), a.canRead(),
                a.canWrite(), a.canDdl(), a.canBreakGlass(), a.expiresAt(), a.jitRequestable(),
                SourceResponse.from(a.sources()));
    }
}
