package com.bablsoft.accessflow.changeledger.api;

/** Base type for change-ledger domain exceptions, mapped to {@code ProblemDetail} by the web layer. */
public abstract class ChangeLedgerException extends RuntimeException {

    protected ChangeLedgerException(String message) {
        super(message);
    }
}
