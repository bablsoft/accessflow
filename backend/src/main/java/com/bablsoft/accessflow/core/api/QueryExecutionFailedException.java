package com.bablsoft.accessflow.core.api;

public final class QueryExecutionFailedException extends QueryExecutionException {

    private final String detail;
    private final String sqlState;
    private final int vendorCode;
    private final boolean outcomeUnknown;

    public QueryExecutionFailedException(String message, String detail, String sqlState,
                                         int vendorCode, Throwable cause) {
        this(message, detail, sqlState, vendorCode, cause, false);
    }

    private QueryExecutionFailedException(String message, String detail, String sqlState,
                                          int vendorCode, Throwable cause, boolean outcomeUnknown) {
        super(message, cause);
        this.detail = detail;
        this.sqlState = sqlState;
        this.vendorCode = vendorCode;
        this.outcomeUnknown = outcomeUnknown;
    }

    /**
     * The statement (or its commit) was sent, and the connection was lost before the target
     * answered: the change may or may not have been applied.
     */
    public static QueryExecutionFailedException outcomeUnknown(String message, String detail,
                                                               String sqlState, int vendorCode,
                                                               Throwable cause) {
        return new QueryExecutionFailedException(message, detail, sqlState, vendorCode, cause, true);
    }

    public String detail() {
        return detail;
    }

    public String sqlState() {
        return sqlState;
    }

    public int vendorCode() {
        return vendorCode;
    }

    /** Whether the change may have been applied although no answer arrived. */
    public boolean outcomeUnknown() {
        return outcomeUnknown;
    }
}
