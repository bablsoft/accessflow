package com.bablsoft.accessflow.changeledger.api;

import com.bablsoft.accessflow.audit.api.RequestAuditContext;

import java.util.UUID;

/** Per-datasource settings of the data change ledger (#1656). */
public interface ChangeLedgerSettingsService {

    /**
     * The datasource's settings, or the defaults when none are stored. Throws the not-found
     * exception of {@code DatasourceAdminService} for a datasource outside the organization.
     */
    ChangeLedgerSettings get(UUID datasourceId, UUID organizationId);

    /**
     * Replaces the settings and writes the audit row in the same transaction.
     *
     * @throws ChangeLedgerUnsupportedEngineException     when enabling it on an engine it cannot record
     * @throws ChangeLedgerSettingsConcurrentUpdateException when {@code command.version()} is stale
     */
    ChangeLedgerSettings update(UUID datasourceId, UUID organizationId,
                                UpdateChangeLedgerSettingsCommand command, UUID actorUserId,
                                RequestAuditContext auditContext);
}
