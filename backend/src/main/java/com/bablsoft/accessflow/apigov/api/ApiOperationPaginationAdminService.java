package com.bablsoft.accessflow.apigov.api;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Per-operation pagination config of an API connector. The connector must belong to
 * {@code organizationId}, otherwise an {@link ApiConnectorNotFoundException} is thrown.
 */
public interface ApiOperationPaginationAdminService {

    /**
     * The operation's own config, else the connector default, else {@link ResolvedApiPagination#NONE}.
     * The default applies only on a REST connector, to an operation the governed catalog classifies as a
     * read. The caller must also check what it is about to send: the catalog describes the operation the
     * request names, not the verb it uses.
     */
    ResolvedApiPagination resolve(UUID connectorId, UUID organizationId, String operationId);

    /** {@link #resolve} for every operation in the governed catalog, keyed by operation id. */
    Map<String, ResolvedApiPagination> resolveAll(UUID connectorId, UUID organizationId);

    /** Every per-operation config on the connector, orphaned ones included. */
    List<ApiOperationPaginationView> list(UUID connectorId, UUID organizationId);

    /**
     * Creates or replaces the operation's own config.
     *
     * @throws InvalidApiPaginationConfigException when the config is incomplete for its strategy, or
     *                                             the operation is not in the governed catalog
     */
    ApiOperationPaginationView upsert(UUID connectorId, UUID organizationId, String operationId,
                                      ApiPaginationConfig config);

    /** Removes the operation's own config, so the connector default applies again. False if it had none. */
    boolean delete(UUID connectorId, UUID organizationId, String operationId);
}
