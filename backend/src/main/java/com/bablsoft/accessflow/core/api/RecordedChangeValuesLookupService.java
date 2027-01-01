package com.bablsoft.accessflow.core.api;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * What the data change ledger still holds for some tables (#1680). Declared here and implemented by
 * the {@code changeledger} module, because {@code lifecycle}, which asks after an erasure, cannot
 * depend on it: {@code changeledger} already reaches {@code lifecycle} through {@code workflow}.
 */
public interface RecordedChangeValuesLookupService {

    /**
     * The number of recorded statements that still have their values, per table name as recorded.
     * A table is matched by its last name part, ignoring case, quotes and schema, because the ledger
     * keeps names as the statements wrote them: it can name a table of another schema. A change
     * made through a view, or directly on a partition or child table, is recorded under that name and
     * is not found.
     *
     * <p>Runs in a transaction of its own, so a failure does not doom the caller's.
     */
    Map<String, Long> countByRecordedTable(UUID organizationId, UUID datasourceId,
                                           Collection<String> tables);
}
