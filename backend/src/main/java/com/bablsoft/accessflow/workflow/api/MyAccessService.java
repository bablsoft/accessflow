package com.bablsoft.accessflow.workflow.api;

import java.util.UUID;

/**
 * "What can I use, and why?" (#1448) — the self-service counterpart of
 * {@link EffectivePermissionExplorerService}. {@code userId} must be the authenticated caller: the
 * answer is meant for that user alone, and nothing here checks who asks.
 */
public interface MyAccessService {

    /** Every active datasource of the organization the user holds an unexpired grant on, by name. */
    MyAccessOverview overview(UUID organizationId, UUID userId);

    /**
     * The user's access on one datasource. Throws {@code DatasourceNotFoundException} unless the
     * datasource is active in the organization and the user holds an unexpired grant on it, so a
     * caller cannot tell a datasource they may not use from one that does not exist. This includes a
     * {@code QUERY_ADMIN} holder without a grant.
     */
    MyDatasourceAccessDetail datasource(UUID organizationId, UUID userId, UUID datasourceId);
}
