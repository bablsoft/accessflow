package com.bablsoft.accessflow.changeledger.api;

import java.util.UUID;

/** The query has no such recorded statement; it may have passed its retention. */
public class DataChangeEntryNotFoundException extends ChangeLedgerException {

    public DataChangeEntryNotFoundException(UUID entryId) {
        super("Recorded data change not found: " + entryId);
    }
}
