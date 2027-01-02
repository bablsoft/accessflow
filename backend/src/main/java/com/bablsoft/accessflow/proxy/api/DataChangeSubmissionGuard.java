package com.bablsoft.accessflow.proxy.api;

import com.bablsoft.accessflow.core.api.DataChangeOrigin;
import com.bablsoft.accessflow.core.api.SqlParseResult;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Tells at submission what the executor would refuse at the end (#1683): a statement the data
 * change ledger cannot record, on a datasource whose ledger refuses those. It decides by the rules
 * the executor uses, from the text alone, so no database is contacted. What depends on the data or
 * the table — row and size limits, a missing primary key, the storage engine — is only known when
 * the statement runs, and the executor checks everything again, as the settings can change.
 *
 * <p>The statement is parsed only where the datasource refuses what it cannot record.
 */
public interface DataChangeSubmissionGuard {

    /** Why the submission would be refused, or empty when nothing in its text stands in the way. */
    Optional<DataChangeUnrecordedReason> findRefusal(UUID organizationId, UUID datasourceId,
                                                     DataChangeOrigin.Kind kind,
                                                     Supplier<SqlParseResult> parsed);

    /**
     * @throws DataChangeUnrecordableException when {@link #findRefusal} finds a reason
     */
    void requireRecordable(UUID organizationId, UUID datasourceId, DataChangeOrigin.Kind kind,
                           Supplier<SqlParseResult> parsed);
}
