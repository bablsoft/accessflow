package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;

/** What a refused submitter is told, the same at submission and at execution. */
final class DataChangeRefusalMessages {

    private DataChangeRefusalMessages() {
    }

    static String key(DataChangeUnrecordedReason reason) {
        return switch (reason) {
            case UNSUPPORTED_STATEMENT -> "error.data_change.unsupported_statement";
            case UNSTABLE_ROWS -> "error.data_change.unstable_rows";
            case UPSERT -> "error.data_change.upsert";
            case NO_TRANSACTIONS -> "error.data_change.no_transactions";
            case REQUEST_GROUP -> "error.data_change.request_group";
            case TOO_MANY_ROWS -> "error.data_change.too_many_rows";
            case TOO_LARGE -> "error.data_change.too_large";
            case ROWS_DIFFER -> "error.data_change.rows_differ";
            case READ_FAILED -> throw new IllegalArgumentException(
                    "READ_FAILED is only met where unrecordable statements may run");
        };
    }
}
