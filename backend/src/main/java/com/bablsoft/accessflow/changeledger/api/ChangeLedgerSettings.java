package com.bablsoft.accessflow.changeledger.api;

import java.time.Instant;
import java.util.UUID;

/**
 * A datasource's change-ledger settings (#1656). A datasource without a stored row reads as
 * {@link #defaults}: off, with {@code version == null}.
 *
 * @param supported          whether the datasource's engine can be recorded at all
 * @param maxRows            most rows one query may change while it is recorded; more refuses the query
 * @param retentionDays      how long a recorded change is kept
 * @param rejectUnrecordable whether an UPDATE or DELETE that cannot be recorded is refused rather
 *                           than run without a record
 * @param version            optimistic version to send back on the next update
 */
public record ChangeLedgerSettings(
        UUID datasourceId,
        boolean supported,
        boolean enabled,
        int maxRows,
        int retentionDays,
        boolean rejectUnrecordable,
        Instant updatedAt,
        Long version) {

    public static final int DEFAULT_MAX_ROWS = 10_000;
    public static final int DEFAULT_RETENTION_DAYS = 365;

    public static ChangeLedgerSettings defaults(UUID datasourceId, boolean supported) {
        return new ChangeLedgerSettings(datasourceId, supported, false, DEFAULT_MAX_ROWS,
                DEFAULT_RETENTION_DAYS, true, null, null);
    }
}
