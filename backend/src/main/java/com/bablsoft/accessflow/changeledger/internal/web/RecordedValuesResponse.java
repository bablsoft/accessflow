package com.bablsoft.accessflow.changeledger.internal.web;

import com.bablsoft.accessflow.changeledger.api.RecordedValuesTable;

import java.time.Instant;
import java.util.List;

record RecordedValuesResponse(List<Table> tables) {

    static RecordedValuesResponse from(List<RecordedValuesTable> tables) {
        return new RecordedValuesResponse(tables.stream().map(table -> new Table(table.tableName(),
                table.entries(), table.rows(), table.firstCapturedAt(), table.lastCapturedAt())).toList());
    }

    record Table(String tableName, long entries, long rows, Instant firstCapturedAt,
                 Instant lastCapturedAt) {
    }
}
