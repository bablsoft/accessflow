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
     * Replaces the settings. The {@code CHANGE_LEDGER_SETTINGS_UPDATED} audit row is written before
     * the save commits: if it cannot be written, nothing is saved. The audit log commits on its own
     * connection, so a save that is then rolled back is followed by a
     * {@code CHANGE_LEDGER_SETTINGS_UPDATE_REVERTED} row; a commit reported as unknown is logged at
     * ERROR instead. A connection lost during {@code COMMIT} counts as rolled back, although the
     * server may have committed.
     *
     * @throws ChangeLedgerUnsupportedEngineException     when enabling it on an engine it cannot record
     * @throws ChangeLedgerSettingsConcurrentUpdateException when {@code command.version()} is stale
     */
    ChangeLedgerSettings update(UUID datasourceId, UUID organizationId,
                                UpdateChangeLedgerSettingsCommand command, UUID actorUserId,
                                RequestAuditContext auditContext);
}
