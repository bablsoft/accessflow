package com.bablsoft.accessflow.proxy.api;

/** What a recorded statement did to its rows (#1656). A soft-deleted DELETE runs as an UPDATE. */
public enum DataChangeOperation {
    UPDATE,
    DELETE
}
