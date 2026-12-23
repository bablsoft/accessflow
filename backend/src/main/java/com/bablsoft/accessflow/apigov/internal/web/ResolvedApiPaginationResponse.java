package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiPaginationSource;
import com.bablsoft.accessflow.apigov.api.ResolvedApiPagination;

public record ResolvedApiPaginationResponse(
        String operationId, ApiPaginationSource source, ApiPaginationConfigResponse config) {

    static ResolvedApiPaginationResponse from(String operationId, ResolvedApiPagination resolved) {
        return new ResolvedApiPaginationResponse(operationId, resolved.source(),
                ApiPaginationConfigResponse.from(resolved.config()));
    }
}
