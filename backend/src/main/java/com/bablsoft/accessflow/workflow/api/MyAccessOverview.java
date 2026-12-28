package com.bablsoft.accessflow.workflow.api;

import java.util.List;

/**
 * The reader's access across datasources (#1448), one row per datasource they hold a grant on.
 *
 * @param queryAdmin the reader holds {@code QUERY_ADMIN}, which skips the per-datasource grant check,
 *                   so datasources missing from the list are open to them too
 */
public record MyAccessOverview(boolean queryAdmin, List<MyDatasourceAccess> datasources) {

    public MyAccessOverview {
        datasources = List.copyOf(datasources);
    }
}
