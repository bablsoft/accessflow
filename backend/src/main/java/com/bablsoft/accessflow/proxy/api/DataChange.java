package com.bablsoft.accessflow.proxy.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * The rows one statement changed (#1656), with their values in text form. A column the submitter
 * may not see in the clear is already masked here: its real values never leave the executor.
 *
 * @param statementIndex    position in the executed batch, {@code 0} for a single statement
 * @param tableName         the table as the statement names it
 * @param primaryKeyColumns empty when the table has no primary key
 */
public record DataChange(int statementIndex, String tableName, DataChangeOperation operation,
                         List<String> primaryKeyColumns, DataChangeAfterState afterState,
                         List<Column> columns, List<Row> rows) {

    public DataChange {
        Objects.requireNonNull(tableName, "tableName");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(afterState, "afterState");
        primaryKeyColumns = List.copyOf(primaryKeyColumns);
        columns = List.copyOf(columns);
        rows = List.copyOf(rows);
    }

    /** {@code masked}: the column's values are kept masked only. */
    public record Column(String name, boolean masked) {

        public Column {
            Objects.requireNonNull(name, "name");
        }
    }

    /**
     * One row's values in column order; a SQL {@code NULL} is {@code null}. {@code after} is
     * {@code null} for a deleted row and for one that could not be found again by primary key.
     * {@code changed} holds the positions of the columns whose value changed. It is told from the
     * real values, because two different ones can have the same mask.
     */
    public record Row(List<String> before, List<String> after, List<Integer> changed) {

        public Row {
            before = Collections.unmodifiableList(new ArrayList<>(before));
            after = after == null ? null : Collections.unmodifiableList(new ArrayList<>(after));
            changed = List.copyOf(changed);
        }
    }
}
