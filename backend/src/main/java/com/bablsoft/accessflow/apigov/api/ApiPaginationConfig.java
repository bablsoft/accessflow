package com.bablsoft.accessflow.apigov.api;

/**
 * How to follow the pages of one API operation. Which fields matter depends on {@code strategy}:
 * {@code CURSOR} uses {@code cursorPath} and {@code cursorParam}; {@code OFFSET} uses
 * {@code offsetParam}, {@code limitParam} and {@code pageSize}; {@code LINK_HEADER} needs none of
 * them. {@code itemsPath} and {@code maxPages} are optional for every strategy. Unused fields are
 * null.
 */
public record ApiPaginationConfig(
        ApiPaginationStrategy strategy,
        /** Dot-path of the next cursor in the response body. */
        String cursorPath,
        /** Query parameter that carries the cursor on the next call. */
        String cursorParam,
        String offsetParam,
        String limitParam,
        Integer pageSize,
        /** Dot-path of the item array to concatenate; null keeps whole page bodies. */
        String itemsPath,
        Integer maxPages) {

    /** No field set. As a connector default it means "clear". */
    public static final ApiPaginationConfig EMPTY =
            new ApiPaginationConfig(null, null, null, null, null, null, null, null);
}
