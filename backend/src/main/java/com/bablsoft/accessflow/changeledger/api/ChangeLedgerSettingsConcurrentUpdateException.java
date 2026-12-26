package com.bablsoft.accessflow.changeledger.api;

/** A settings write carried a stale version, or lost a race with another save. */
public class ChangeLedgerSettingsConcurrentUpdateException extends ChangeLedgerException {

    public ChangeLedgerSettingsConcurrentUpdateException() {
        super("Change ledger settings were changed concurrently");
    }
}
