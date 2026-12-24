package com.bablsoft.accessflow.changeledger.api;

import com.bablsoft.accessflow.audit.api.RequestAuditContext;

import java.util.UUID;

/**
 * Reads what the ledger recorded for a query (#1656). That something was recorded is visible to
 * whoever may read the query. The row values follow the query's results: its submitter, or a
 * {@code QUERY_ADMIN} holder. A submitter additionally needs read access to the datasource, so an
 * {@code UPDATE} never shows rows to someone who may only write, and
 * reads no more than a query would give them: their row limit applies to every recorded statement and
 * each page spends their data budget. Every page anyone else reads is audited.
 */
public interface DataChangeLedgerService {

    /**
     * The recorded statements, oldest first; empty when nothing was recorded.
     *
     * @throws com.bablsoft.accessflow.core.api.QueryRequestNotFoundException when the viewer may
     *         not read the query
     */
    DataChangeLog listForQuery(UUID queryRequestId, DataChangeViewer viewer);

    /**
     * One page of a recorded statement's rows. {@code page} and {@code size} are brought into range.
     *
     * @throws com.bablsoft.accessflow.core.api.QueryRequestNotFoundException when the viewer may
     *         not read the query
     * @throws DataChangeValuesForbiddenException when the viewer may read the query but not the values
     * @throws DataChangeEntryNotFoundException   when the query has no such recorded statement
     * @throws com.bablsoft.accessflow.core.api.DataBudgetExhaustedException when the submitter has used
     *         up a data budget of the datasource
     */
    DataChangeRowsView rows(UUID queryRequestId, UUID entryId, DataChangeViewer viewer, int page, int size,
                            RequestAuditContext auditContext);
}
