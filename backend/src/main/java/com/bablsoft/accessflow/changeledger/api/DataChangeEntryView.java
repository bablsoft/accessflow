package com.bablsoft.accessflow.changeledger.api;

import com.bablsoft.accessflow.proxy.api.DataChangeAfterState;
import com.bablsoft.accessflow.proxy.api.DataChangeOperation;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One statement that changed rows, without its values. Exactly one of {@code afterState} and
 * {@code unrecordedReason} is set: the second says why the rows of the statement are not in the ledger.
 * {@code purgedAt} is set when an administrator removed the values before they expired.
 */
public record DataChangeEntryView(UUID id, int statementIndex, String tableName,
                                  DataChangeOperation operation, long rowCount,
                                  List<String> primaryKeyColumns, DataChangeAfterState afterState,
                                  DataChangeUnrecordedReason unrecordedReason,
                                  DataChangeEntryState state, Instant capturedAt, Instant expiresAt,
                                  Instant purgedAt) {
}
