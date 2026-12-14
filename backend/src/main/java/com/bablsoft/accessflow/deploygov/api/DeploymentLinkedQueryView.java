package com.bablsoft.accessflow.deploygov.api;

import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;

import java.util.UUID;

/**
 * A governed query request a deployment request ships (#1030). {@code status}, {@code queryType}
 * and the datasource are read live from the query when the view is built, never from a stored copy.
 */
public record DeploymentLinkedQueryView(
        UUID queryRequestId,
        int sequenceOrder,
        QueryStatus status,
        QueryType queryType,
        UUID datasourceId,
        String datasourceName) {
}
