package com.bablsoft.accessflow.proxy.api;

/**
 * A submitted statement that the data change ledger can never record, on a datasource that refuses
 * such statements (#1683). Its message is localized where it is thrown and meant for the submitter.
 */
public final class DataChangeUnrecordableException extends RuntimeException {

    private final DataChangeUnrecordedReason reason;

    public DataChangeUnrecordableException(DataChangeUnrecordedReason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public DataChangeUnrecordedReason reason() {
        return reason;
    }
}
