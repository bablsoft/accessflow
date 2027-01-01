package com.bablsoft.accessflow.changeledger.internal.web;

import com.bablsoft.accessflow.changeledger.api.DataChangeEntryState;
import com.bablsoft.accessflow.changeledger.api.DataChangeEntryView;
import com.bablsoft.accessflow.proxy.api.DataChangeAfterState;
import com.bablsoft.accessflow.proxy.api.DataChangeOperation;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

record DataChangeEntryResponse(
        UUID id,
        int statementIndex,
        String tableName,
        DataChangeOperation operation,
        long rowCount,
        List<String> primaryKeyColumns,
        DataChangeAfterState afterState,
        DataChangeUnrecordedReason unrecordedReason,
        DataChangeEntryState state,
        Instant capturedAt,
        Instant expiresAt,
        Instant purgedAt) {

    static DataChangeEntryResponse from(DataChangeEntryView view) {
        return new DataChangeEntryResponse(view.id(), view.statementIndex(), view.tableName(),
                view.operation(), view.rowCount(), view.primaryKeyColumns(), view.afterState(),
                view.unrecordedReason(), view.state(), view.capturedAt(), view.expiresAt(),
                view.purgedAt());
    }
}
