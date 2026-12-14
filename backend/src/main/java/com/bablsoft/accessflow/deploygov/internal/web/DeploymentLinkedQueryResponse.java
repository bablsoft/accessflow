package com.bablsoft.accessflow.deploygov.internal.web;

import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.deploygov.api.DeploymentLinkedQueryView;

import java.util.UUID;

public record DeploymentLinkedQueryResponse(
        UUID queryRequestId, int sequenceOrder, QueryStatus status, QueryType queryType,
        UUID datasourceId, String datasourceName) {

    static DeploymentLinkedQueryResponse from(DeploymentLinkedQueryView view) {
        return new DeploymentLinkedQueryResponse(view.queryRequestId(), view.sequenceOrder(),
                view.status(), view.queryType(), view.datasourceId(), view.datasourceName());
    }
}
