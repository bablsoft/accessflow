package com.bablsoft.accessflow.apigov.api;

/** How the next page of a paginated API operation is found. */
public enum ApiPaginationStrategy {

    /** A value read from the response is sent as a query parameter on the next call. */
    CURSOR,

    /** An offset and a limit parameter advance by a fixed page size. */
    OFFSET,

    /** The RFC 8288 {@code Link} response header names the next page ({@code rel="next"}). */
    LINK_HEADER
}
