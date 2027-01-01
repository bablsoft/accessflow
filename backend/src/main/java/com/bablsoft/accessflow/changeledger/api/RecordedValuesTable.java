package com.bablsoft.accessflow.changeledger.api;

import java.time.Instant;

/**
 * What the ledger holds for one table, counting only statements whose values are still there.
 *
 * @param tableName the table as the statements wrote it, so one table can appear under two spellings
 */
public record RecordedValuesTable(String tableName, long entries, long rows,
                                  Instant firstCapturedAt, Instant lastCapturedAt) {
}
