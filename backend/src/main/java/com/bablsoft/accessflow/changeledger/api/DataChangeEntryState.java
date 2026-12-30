package com.bablsoft.accessflow.changeledger.api;

/** Whether the customer database is known to have committed a recorded change. */
public enum DataChangeEntryState {
    /**
     * Stored just before the customer commit and not confirmed since: AccessFlow stopped in
     * between, or the commit's answer was lost. The change may or may not have been applied.
     */
    PENDING,
    COMMITTED
}
