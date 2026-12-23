package com.bablsoft.accessflow.apigov.internal.client;

import com.bablsoft.accessflow.apigov.api.ApiPaginationStopReason;

/**
 * Outcome of a governed call that may have been fetched page by page (#980). {@code merged} is what is
 * masked and stored. {@code reason} is null when the call was not paginated at all, and then
 * {@code pagesFetched} is 1. {@code itemsPath} is set only when {@code merged} holds items lifted out of
 * their page envelope, so masking can match paths written for a single page.
 */
public record PaginatedCallResult(ApiCallResult merged, int pagesFetched, ApiPaginationStopReason reason,
                                  String itemsPath) {

    public static PaginatedCallResult single(ApiCallResult result) {
        return new PaginatedCallResult(result, 1, null, null);
    }
}
