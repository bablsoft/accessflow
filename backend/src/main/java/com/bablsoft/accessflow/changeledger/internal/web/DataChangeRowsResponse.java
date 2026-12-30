package com.bablsoft.accessflow.changeledger.internal.web;

import com.bablsoft.accessflow.changeledger.api.DataChangeRowsView;

import java.util.List;

record DataChangeRowsResponse(
        DataChangeEntryResponse entry,
        List<Column> columns,
        List<Row> rows,
        long readableRows,
        boolean cutByBudget,
        int page,
        int size) {

    record Column(String name, boolean primaryKey, boolean masked) {
    }

    record Row(List<String> before, List<String> after, List<Boolean> changed) {
    }

    static DataChangeRowsResponse from(DataChangeRowsView view) {
        return new DataChangeRowsResponse(DataChangeEntryResponse.from(view.entry()),
                view.columns().stream()
                        .map(c -> new Column(c.name(), c.primaryKey(), c.masked())).toList(),
                view.rows().stream()
                        .map(r -> new Row(r.before(), r.after(), r.changed())).toList(),
                view.readableRows(), view.cutByBudget(), view.page(), view.size());
    }
}
