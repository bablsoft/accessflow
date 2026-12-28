package com.bablsoft.accessflow.workflow.api;

import com.bablsoft.accessflow.core.api.DbType;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What the reader may do on one datasource (#1448): the merged capabilities and the grants behind
 * them.
 *
 * @param expiresAt      when the merged access lapses, {@code null} when it never does
 * @param jitRequestable {@code false} when a direct grant without expiry would make the approval of an
 *                       access request fail
 * @param sources        the direct grant first, then group grants by group name
 */
public record MyDatasourceAccess(UUID datasourceId, String name, DbType dbType, boolean canRead,
                                 boolean canWrite, boolean canDdl, boolean canBreakGlass,
                                 Instant expiresAt, boolean jitRequestable,
                                 List<MyAccessSource> sources) {

    public MyDatasourceAccess {
        sources = List.copyOf(sources);
    }
}
