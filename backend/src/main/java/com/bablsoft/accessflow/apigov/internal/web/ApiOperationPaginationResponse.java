package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiOperationPaginationView;

import java.time.Instant;
import java.util.UUID;

public record ApiOperationPaginationResponse(
        UUID id, String operationId, ApiPaginationConfigResponse config, boolean orphaned,
        Instant createdAt, Instant updatedAt) {

    static ApiOperationPaginationResponse from(ApiOperationPaginationView v) {
        return new ApiOperationPaginationResponse(v.id(), v.operationId(),
                ApiPaginationConfigResponse.from(v.config()), v.orphaned(), v.createdAt(), v.updatedAt());
    }
}
