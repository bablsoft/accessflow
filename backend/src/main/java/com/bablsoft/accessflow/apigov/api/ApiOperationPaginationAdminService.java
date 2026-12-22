package com.bablsoft.accessflow.apigov.api;

import java.util.List;
import java.util.UUID;

/**
 * Per-operation pagination config of an API connector. The connector must belong to
 * {@code organizationId}, otherwise an {@link ApiConnectorNotFoundException} is thrown.
 */
public interface ApiOperationPaginationAdminService {

    /** The operation's own config, else the connector default, else {@link ResolvedApiPagination#NONE}. */
    ResolvedApiPagination resolve(UUID connectorId, UUID organizationId, String operationId);

    /** Every per-operation config on the connector, orphaned ones included. */
    List<ApiOperationPaginationView> list(UUID connectorId, UUID organizationId);

    /** @throws InvalidApiPaginationConfigException when the config is incomplete for its strategy */
    ApiOperationPaginationView upsert(UUID connectorId, UUID organizationId, String operationId,
                                      ApiPaginationConfig config);

    /** Removes the operation's own config, so the connector default applies again. */
    void delete(UUID connectorId, UUID organizationId, String operationId);
}
