package com.bablsoft.accessflow.changeledger.api;

/** A {@link RecordedValuesFilter} whose start is after its end. */
public class RecordedValuesRangeInvalidException extends ChangeLedgerException {

    public RecordedValuesRangeInvalidException() {
        super("The start of the time range is after its end");
    }
}
