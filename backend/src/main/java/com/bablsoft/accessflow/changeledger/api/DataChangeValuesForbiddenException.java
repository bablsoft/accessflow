package com.bablsoft.accessflow.changeledger.api;

import java.util.UUID;

/** The viewer may read the query but not the row values it changed. */
public class DataChangeValuesForbiddenException extends ChangeLedgerException {

    public DataChangeValuesForbiddenException(UUID queryRequestId) {
        super("Recorded values are not readable by the caller for query " + queryRequestId);
    }
}
