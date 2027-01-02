package com.bablsoft.accessflow.proxy.api;

/** Whether a recorded statement carries the values its rows had afterwards (#1656). */
public enum DataChangeAfterState {
    /** The rows were read again by primary key. */
    RECORDED,
    /** The table has no valid primary key to read the rows again by: only the values before are kept. */
    NO_PRIMARY_KEY,
    /** The statement rewrote the primary key, so a row cannot be told by it afterwards. */
    PRIMARY_KEY_CHANGED,
    /** The rows are gone. */
    DELETED
}
