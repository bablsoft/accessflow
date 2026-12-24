package com.bablsoft.accessflow.proxy.api;

/** Why a statement ran without its row values being recorded (#1656). */
public enum DataChangeUnrecordedReason {
    /** More than one table, WITH, or LIMIT. */
    UNSUPPORTED_STATEMENT,
    /** Its WHERE can pick other rows each time it runs. */
    UNSTABLE_ROWS,
    /** An INSERT that updates the rows it conflicts with. */
    UPSERT,
    /** Members of a request group are not recorded yet. */
    REQUEST_GROUP,
    TOO_MANY_ROWS,
    TOO_LARGE,
    /** The rows changed were not the rows read. */
    ROWS_DIFFER,
    /** The database refused one of the extra reads. */
    READ_FAILED
}
