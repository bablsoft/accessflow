package com.bablsoft.accessflow.proxy.api;

import java.util.Objects;

/**
 * A statement that changed rows of a datasource whose ledger is on, without its values being
 * recorded (#1656).
 *
 * @param statementIndex position in the executed batch, {@code 0} for a single statement
 * @param tableName      the table as the statement names it
 * @param operation      an upsert counts as the UPDATE it may have done
 * @param affectedRows   as the database counted them
 */
public record UnrecordedDataChange(int statementIndex, String tableName,
                                   DataChangeOperation operation, long affectedRows,
                                   DataChangeUnrecordedReason reason) {

    public UnrecordedDataChange {
        Objects.requireNonNull(tableName, "tableName");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(reason, "reason");
    }
}
