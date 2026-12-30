package com.bablsoft.accessflow.changeledger.internal.web;

import com.bablsoft.accessflow.changeledger.api.DataChangeLog;

import java.util.List;

record DataChangeLogResponse(boolean valuesReadable, List<DataChangeEntryResponse> entries) {

    static DataChangeLogResponse from(DataChangeLog log) {
        return new DataChangeLogResponse(log.valuesReadable(),
                log.entries().stream().map(DataChangeEntryResponse::from).toList());
    }
}
