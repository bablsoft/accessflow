package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiPaginationSource;
import com.bablsoft.accessflow.apigov.api.ResolvedApiPagination;

import java.util.List;

public record ApiOperationResponse(
        String operationId, String verb, String path, String summary, boolean write,
        List<String> tags, Boolean deprecated,
        ApiPaginationConfigResponse pagination, ApiPaginationSource paginationSource) {

    /** Without pagination: a preview or a drift finding describes an operation, not how it runs. */
    static ApiOperationResponse from(ApiOperation o) {
        return new ApiOperationResponse(o.operationId(), o.verb(), o.path(), o.summary(), o.write(),
                o.tags(), o.deprecated(), null, null);
    }

    static ApiOperationResponse from(ApiOperation o, ResolvedApiPagination pagination) {
        return new ApiOperationResponse(o.operationId(), o.verb(), o.path(), o.summary(), o.write(),
                o.tags(), o.deprecated(), ApiPaginationConfigResponse.from(pagination.config()),
                pagination.source());
    }
}
