package com.bablsoft.accessflow.proxy.api;

/** Why a statement ran without its row values being recorded (#1656). */
public enum DataChangeUnrecordedReason {
    /** More than one table, WITH, or LIMIT. */
    UNSUPPORTED_STATEMENT,
    /**
     * Its WHERE can pick other rows each time it runs, and no primary key names those it picked: there
     * is none, or it does not cover the child tables of an inherited PostgreSQL table.
     */
    UNSTABLE_ROWS,
    /** The storage engine of the table cannot roll a change back. */
    NO_TRANSACTIONS,
    /** An INSERT that updates the rows it conflicts with. */
    UPSERT,
    /** Members of a request group are not recorded yet. */
    REQUEST_GROUP,
    TOO_MANY_ROWS,
    TOO_LARGE,
    /** The rows changed were not the rows read, or one of them was not found again. */
    ROWS_DIFFER,
    /** The database refused one of the extra reads. */
    READ_FAILED
}
