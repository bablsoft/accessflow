package com.bablsoft.accessflow.changeledger.internal.web;

import com.bablsoft.accessflow.changeledger.api.DataChangePurgeResult;

record PurgeRecordedValuesResponse(long purgedEntries, long purgedRows) {

    static PurgeRecordedValuesResponse from(DataChangePurgeResult result) {
        return new PurgeRecordedValuesResponse(result.entries(), result.rows());
    }
}
