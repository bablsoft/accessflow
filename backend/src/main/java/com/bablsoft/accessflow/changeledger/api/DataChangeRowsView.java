package com.bablsoft.accessflow.changeledger.api;

import java.util.List;

/**
 * One page of a recorded statement's rows, masked as the submitter's own results were.
 *
 * @param readableRows how many of the statement's rows the viewer may page through: fewer than its
 *                     row count when the submitter's own row limit is lower
 * @param cutByBudget  the page ends early because the submitter's data budget covers no more rows
 */
public record DataChangeRowsView(DataChangeEntryView entry, List<Column> columns, List<Row> rows,
                                 long readableRows, boolean cutByBudget, int page, int size) {

    public record Column(String name, boolean primaryKey, boolean masked) {
    }

    /**
     * Values in column order. {@code after} is {@code null} when the row has no recorded values
     * afterwards. {@code changed} compares the real values, so it also holds for a masked column.
     */
    public record Row(List<String> before, List<String> after, List<Boolean> changed) {
    }
}
