package com.bablsoft.accessflow.apigov.api;

/** Why a paginated fetch stopped asking for more pages. */
public enum ApiPaginationStopReason {

    /** The upstream had no further page. */
    END,

    /** The configured page ceiling was reached. */
    MAX_PAGES,

    /** The next page would have pushed the merged body over the response-size cap. */
    BYTE_CAP,

    /** The connector's rate limit refused the next call. */
    RATE_LIMIT
}
