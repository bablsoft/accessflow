package com.bablsoft.accessflow.apigov.api;

/** Where a resolved pagination config came from. */
public enum ApiPaginationSource {

    /** The operation's own config. */
    OPERATION,

    /** The connector's default. */
    CONNECTOR,

    /** Neither is set: the operation runs as a single call. */
    NONE
}
