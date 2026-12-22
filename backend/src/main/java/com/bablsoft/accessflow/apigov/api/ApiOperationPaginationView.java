package com.bablsoft.accessflow.apigov.api;

import java.time.Instant;
import java.util.UUID;

/**
 * One operation's own pagination config. {@code orphaned} is true when the operation is no longer in
 * the connector's governed catalog.
 */
public record ApiOperationPaginationView(
        UUID id,
        UUID connectorId,
        String operationId,
        ApiPaginationConfig config,
        boolean orphaned,
        Instant createdAt,
        Instant updatedAt) {
}
