package com.bablsoft.accessflow.changeledger.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.changeledger.api.ChangeLedgerSettings;
import com.bablsoft.accessflow.changeledger.api.ChangeLedgerSettingsConcurrentUpdateException;
import com.bablsoft.accessflow.changeledger.api.ChangeLedgerSettingsService;
import com.bablsoft.accessflow.changeledger.api.ChangeLedgerUnsupportedEngineException;
import com.bablsoft.accessflow.changeledger.api.UpdateChangeLedgerSettingsCommand;
import com.bablsoft.accessflow.changeledger.internal.persistence.entity.ChangeLedgerSettingsEntity;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.ChangeLedgerSettingsRepository;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
class DefaultChangeLedgerSettingsService implements ChangeLedgerSettingsService {

    static final String DATASOURCE_UNIQUE_CONSTRAINT = "uq_change_ledger_settings_datasource";

    private final ChangeLedgerSettingsRepository repository;
    private final DatasourceAdminService datasourceAdminService;
    private final AuditLogService auditLogService;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public ChangeLedgerSettings get(UUID datasourceId, UUID organizationId) {
        var supported = ChangeLedgerEngines.supports(
                datasourceAdminService.getForAdmin(datasourceId, organizationId).dbType());
        return repository.findByDatasourceIdAndOrganizationId(datasourceId, organizationId)
                .map(entity -> toSettings(entity, supported))
                .orElseGet(() -> ChangeLedgerSettings.defaults(datasourceId, supported));
    }

    @Override
    @Transactional
    public ChangeLedgerSettings update(UUID datasourceId, UUID organizationId,
                                       UpdateChangeLedgerSettingsCommand command, UUID actorUserId,
                                       RequestAuditContext auditContext) {
        var dbType = datasourceAdminService.getForAdmin(datasourceId, organizationId).dbType();
        var supported = ChangeLedgerEngines.supports(dbType);
        if (command.enabled() && !supported) {
            throw new ChangeLedgerUnsupportedEngineException(dbType);
        }
        var existing = repository.findByDatasourceIdAndOrganizationId(datasourceId, organizationId);
        var expected = command.version();
        if (existing.isPresent() ? expected == null || existing.get().getVersion() != expected
                : expected != null) {
            throw new ChangeLedgerSettingsConcurrentUpdateException();
        }
        var previous = existing.map(entity -> toSettings(entity, supported))
                .orElseGet(() -> ChangeLedgerSettings.defaults(datasourceId, supported));
        var now = clock.instant();
        var entity = existing.orElseGet(() -> {
            var created = new ChangeLedgerSettingsEntity();
            created.setId(UUID.randomUUID());
            created.setOrganizationId(organizationId);
            created.setDatasourceId(datasourceId);
            created.setCreatedAt(now);
            return created;
        });
        entity.setEnabled(command.enabled());
        entity.setMaxRows(command.maxRows());
        entity.setRetentionDays(command.retentionDays());
        entity.setRejectUnrecordable(command.rejectUnrecordable());
        entity.setUpdatedBy(actorUserId);
        entity.setUpdatedAt(now);
        var current = toSettings(save(entity), supported);
        // Before the commit on purpose: turning the ledger off must not take effect without its
        // audit row, so a failed audit write rolls the save back. The audit log commits on its own
        // connection, so a save that then fails at commit is recorded as reverted.
        audit(datasourceId, organizationId, actorUserId, auditContext, previous, current);
        recordRevertOnRollback(datasourceId, organizationId, actorUserId, auditContext, current);
        return current;
    }

    private ChangeLedgerSettingsEntity save(ChangeLedgerSettingsEntity entity) {
        try {
            return repository.saveAndFlush(entity);
        } catch (OptimisticLockingFailureException ex) {
            throw new ChangeLedgerSettingsConcurrentUpdateException();
        } catch (DataIntegrityViolationException ex) {
            // Only two first saves racing on the one-row-per-datasource constraint are a
            // concurrent update; any other violation keeps its own identity.
            var cause = ex.getMostSpecificCause().getMessage();
            if (cause != null && cause.contains(DATASOURCE_UNIQUE_CONSTRAINT)) {
                throw new ChangeLedgerSettingsConcurrentUpdateException();
            }
            throw ex;
        }
    }

    private void audit(UUID datasourceId, UUID organizationId, UUID actorUserId,
                       RequestAuditContext auditContext, ChangeLedgerSettings previous,
                       ChangeLedgerSettings current) {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("before", snapshot(previous));
        metadata.put("after", snapshot(current));
        auditLogService.record(new AuditEntry(AuditAction.CHANGE_LEDGER_SETTINGS_UPDATED,
                AuditResourceType.DATASOURCE, datasourceId, organizationId, actorUserId, metadata,
                auditContext == null ? null : auditContext.ipAddress(),
                auditContext == null ? null : auditContext.userAgent()));
    }

    /**
     * The audit log is append-only, so an {@code UPDATED} row for a save that rolled back is
     * answered by a {@code REVERTED} row carrying the settings that did not take effect. A commit
     * reported as unknown writes no row, since either answer could be false; it is logged. A
     * connection lost during {@code COMMIT} is reported as a rollback, although the server may have
     * committed: the stored settings decide then, not the row.
     */
    private void recordRevertOnRollback(UUID datasourceId, UUID organizationId, UUID actorUserId,
                                        RequestAuditContext auditContext, ChangeLedgerSettings attempted) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_UNKNOWN) {
                    log.error("Change ledger settings save for datasource {} by user {} ended in an unknown "
                            + "state after its audit row was written; check whether the change took effect",
                            datasourceId, actorUserId);
                    return;
                }
                if (status != STATUS_ROLLED_BACK) {
                    return;
                }
                try {
                    auditLogService.record(new AuditEntry(AuditAction.CHANGE_LEDGER_SETTINGS_UPDATE_REVERTED,
                            AuditResourceType.DATASOURCE, datasourceId, organizationId, actorUserId,
                            Map.of("attempted", snapshot(attempted)),
                            auditContext == null ? null : auditContext.ipAddress(),
                            auditContext == null ? null : auditContext.userAgent()));
                } catch (RuntimeException ex) {
                    // Nothing can be rolled back any more; the caller already sees the failed save.
                    log.error("Change ledger settings save for datasource {} rolled back after its audit "
                            + "row was written, and the revert could not be audited", datasourceId, ex);
                }
            }
        });
    }

    private static Map<String, Object> snapshot(ChangeLedgerSettings settings) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("enabled", settings.enabled());
        values.put("max_rows", settings.maxRows());
        values.put("retention_days", settings.retentionDays());
        values.put("reject_unrecordable", settings.rejectUnrecordable());
        return values;
    }

    private static ChangeLedgerSettings toSettings(ChangeLedgerSettingsEntity entity, boolean supported) {
        return new ChangeLedgerSettings(entity.getDatasourceId(), supported, entity.isEnabled(),
                entity.getMaxRows(), entity.getRetentionDays(), entity.isRejectUnrecordable(),
                entity.getUpdatedAt(), entity.getVersion());
    }
}
