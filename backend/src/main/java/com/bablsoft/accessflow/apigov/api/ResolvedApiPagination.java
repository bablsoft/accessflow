package com.bablsoft.accessflow.apigov.api;

/**
 * The pagination config that applies to one operation, and where it came from. {@code config} is null
 * exactly when {@code source} is {@link ApiPaginationSource#NONE}.
 */
public record ResolvedApiPagination(ApiPaginationConfig config, ApiPaginationSource source) {

    public static final ResolvedApiPagination NONE = new ResolvedApiPagination(null, ApiPaginationSource.NONE);
}
