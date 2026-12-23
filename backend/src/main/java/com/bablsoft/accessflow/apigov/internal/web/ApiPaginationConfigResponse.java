package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiPaginationConfig;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStrategy;

public record ApiPaginationConfigResponse(
        ApiPaginationStrategy strategy, String cursorPath, String cursorParam, String offsetParam,
        String limitParam, Integer pageSize, String itemsPath, Integer maxPages) {

    /** Null for null: no config applies. */
    static ApiPaginationConfigResponse from(ApiPaginationConfig c) {
        return c == null ? null : new ApiPaginationConfigResponse(c.strategy(), c.cursorPath(),
                c.cursorParam(), c.offsetParam(), c.limitParam(), c.pageSize(), c.itemsPath(), c.maxPages());
    }
}
