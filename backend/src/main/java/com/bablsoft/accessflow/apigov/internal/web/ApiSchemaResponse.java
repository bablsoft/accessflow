package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.api.ApiSchemaType;
import com.bablsoft.accessflow.apigov.api.ApiSchemaView;

import java.time.Instant;
import java.util.UUID;

public record ApiSchemaResponse(
        UUID id,
        ApiSchemaType schemaType,
        String sourceUrl,
        int operationCount,
        int totalOperationCount,
        OperationFilterResponse operationFilter,
        ApiAuthMethod detectedAuthMethod,
        Integer refreshIntervalMinutes,
        boolean autoAcceptAdditions,
        UUID currentRevisionId,
        Instant lastRefreshAt,
        String lastRefreshError,
        Instant createdAt) {

    static ApiSchemaResponse from(ApiSchemaView v) {
        return new ApiSchemaResponse(v.id(), v.schemaType(), v.sourceUrl(), v.operationCount(),
                v.totalOperationCount(), OperationFilterResponse.from(v.operationFilter()),
                v.detectedAuthMethod(), v.refreshIntervalMinutes(), v.autoAcceptAdditions(), v.currentRevisionId(), v.lastRefreshAt(),
                v.lastRefreshError(), v.createdAt());
    }

    /**
     * For a caller who cannot manage connectors: the source URL may carry a token, and a refresh
     * error quotes that URL and the upstream's answer.
     */
    static ApiSchemaResponse withoutSource(ApiSchemaView v) {
        return new ApiSchemaResponse(v.id(), v.schemaType(), null, v.operationCount(),
                v.totalOperationCount(), OperationFilterResponse.from(v.operationFilter()),
                v.detectedAuthMethod(), v.refreshIntervalMinutes(), v.autoAcceptAdditions(), v.currentRevisionId(), v.lastRefreshAt(),
                null, v.createdAt());
    }
}
