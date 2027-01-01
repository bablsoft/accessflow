package com.bablsoft.accessflow.changeledger.internal;

import com.bablsoft.accessflow.CapturedLogs;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.changeledger.api.ChangeLedgerSettings;
import com.bablsoft.accessflow.changeledger.api.ChangeLedgerSettingsConcurrentUpdateException;
import com.bablsoft.accessflow.changeledger.api.ChangeLedgerUnsupportedEngineException;
import com.bablsoft.accessflow.changeledger.api.UpdateChangeLedgerSettingsCommand;
import com.bablsoft.accessflow.changeledger.internal.persistence.entity.ChangeLedgerSettingsEntity;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.ChangeLedgerSettingsRepository;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.core.api.DatasourceView;
import com.bablsoft.accessflow.core.api.DbType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultChangeLedgerSettingsServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");

    @Mock
    private ChangeLedgerSettingsRepository repository;
    @Mock
    private DatasourceAdminService datasourceAdminService;
    @Mock
    private AuditLogService auditLogService;

    private final UUID datasourceId = UUID.randomUUID();
    private final UUID orgId = UUID.randomUUID();
    private final UUID actorId = UUID.randomUUID();
    private final RequestAuditContext auditContext = new RequestAuditContext("203.0.113.9", "test-agent");

    private DefaultChangeLedgerSettingsService service() {
        return new DefaultChangeLedgerSettingsService(repository, datasourceAdminService, auditLogService,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private void datasourceIs(DbType dbType) {
        var view = mock(DatasourceView.class);
        when(view.dbType()).thenReturn(dbType);
        when(datasourceAdminService.getForAdmin(datasourceId, orgId)).thenReturn(view);
    }

    private ChangeLedgerSettingsEntity stored(long version) {
        var entity = new ChangeLedgerSettingsEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(orgId);
        entity.setDatasourceId(datasourceId);
        entity.setEnabled(true);
        entity.setMaxRows(500);
        entity.setRetentionDays(30);
        entity.setRejectUnrecordable(false);
        entity.setVersion(version);
        entity.setUpdatedAt(NOW.minusSeconds(60));
        when(repository.findByDatasourceIdAndOrganizationId(datasourceId, orgId)).thenReturn(Optional.of(entity));
        return entity;
    }

    private static UpdateChangeLedgerSettingsCommand command(boolean enabled, Long version) {
        return new UpdateChangeLedgerSettingsCommand(enabled, 2000, 90, true, version);
    }

    @Test
    void getAnswersTheDefaultsWhenNothingIsStored() {
        datasourceIs(DbType.POSTGRESQL);

        assertThat(service().get(datasourceId, orgId))
                .isEqualTo(new ChangeLedgerSettings(datasourceId, true, false, 10_000, 365, true, null, null));
    }

    @Test
    void getAnswersTheStoredRowAndWhetherTheEngineIsSupported() {
        datasourceIs(DbType.ORACLE);
        stored(3);

        assertThat(service().get(datasourceId, orgId)).isEqualTo(new ChangeLedgerSettings(
                datasourceId, false, true, 500, 30, false, NOW.minusSeconds(60), 3L));
    }

    @Test
    void aDatasourceOutsideTheOrganizationIsNotFound() {
        when(datasourceAdminService.getForAdmin(datasourceId, orgId))
                .thenThrow(new DatasourceNotFoundException(datasourceId));

        assertThatThrownBy(() -> service().get(datasourceId, orgId))
                .isInstanceOf(DatasourceNotFoundException.class);
        assertThatThrownBy(() -> service().update(datasourceId, orgId, command(true, null), actorId, auditContext))
                .isInstanceOf(DatasourceNotFoundException.class);
        verifyNoInteractions(repository, auditLogService);
    }

    @Test
    void theFirstSaveCreatesTheRowAndAuditsBothStates() {
        datasourceIs(DbType.MYSQL);
        when(repository.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));

        var saved = service().update(datasourceId, orgId, command(true, null), actorId, auditContext);

        assertThat(saved).isEqualTo(new ChangeLedgerSettings(datasourceId, true, true, 2000, 90, true, NOW, 0L));
        var entity = ArgumentCaptor.forClass(ChangeLedgerSettingsEntity.class);
        verify(repository).saveAndFlush(entity.capture());
        assertThat(entity.getValue().getOrganizationId()).isEqualTo(orgId);
        assertThat(entity.getValue().getUpdatedBy()).isEqualTo(actorId);
        assertThat(entity.getValue().getCreatedAt()).isEqualTo(NOW);
        var audit = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(audit.capture());
        assertThat(audit.getValue()).isEqualTo(new AuditEntry(AuditAction.CHANGE_LEDGER_SETTINGS_UPDATED,
                AuditResourceType.DATASOURCE, datasourceId, orgId, actorId,
                Map.of("before", Map.of("enabled", false, "max_rows", 10_000, "retention_days", 365,
                                "reject_unrecordable", true),
                        "after", Map.of("enabled", true, "max_rows", 2000, "retention_days", 90,
                                "reject_unrecordable", true)),
                "203.0.113.9", "test-agent"));
    }

    @Test
    void anUpdateWithTheCurrentVersionReplacesTheRow() {
        datasourceIs(DbType.MARIADB);
        var entity = stored(3);
        when(repository.saveAndFlush(entity)).thenReturn(entity);

        var saved = service().update(datasourceId, orgId, command(false, 3L), actorId, null);

        assertThat(saved.enabled()).isFalse();
        assertThat(saved.maxRows()).isEqualTo(2000);
        assertThat(saved.updatedAt()).isEqualTo(NOW);
    }

    @Test
    void aStaleOrMisplacedVersionIsAConflict() {
        datasourceIs(DbType.POSTGRESQL);
        var service = service();
        assertThatThrownBy(() -> service.update(datasourceId, orgId, command(true, 1L), actorId, auditContext))
                .isInstanceOf(ChangeLedgerSettingsConcurrentUpdateException.class);

        stored(3);
        assertThatThrownBy(() -> service.update(datasourceId, orgId, command(true, 2L), actorId, auditContext))
                .isInstanceOf(ChangeLedgerSettingsConcurrentUpdateException.class);
        assertThatThrownBy(() -> service.update(datasourceId, orgId, command(true, null), actorId, auditContext))
                .isInstanceOf(ChangeLedgerSettingsConcurrentUpdateException.class);
        verify(repository, never()).saveAndFlush(any());
        verifyNoInteractions(auditLogService);
    }

    @Test
    void onlyRacesOnTheSettingsRowReadAsConflicts() {
        datasourceIs(DbType.POSTGRESQL);
        when(repository.saveAndFlush(any()))
                .thenThrow(new ObjectOptimisticLockingFailureException(ChangeLedgerSettingsEntity.class, "id"))
                .thenThrow(new DataIntegrityViolationException("duplicate", new RuntimeException(
                        "violates unique constraint \"uq_change_ledger_settings_datasource\"")))
                .thenThrow(new DataIntegrityViolationException("check", new RuntimeException(
                        "violates check constraint \"chk_change_ledger_settings_max_rows\"")));
        var service = service();

        assertThatThrownBy(() -> service.update(datasourceId, orgId, command(true, null), actorId, auditContext))
                .isInstanceOf(ChangeLedgerSettingsConcurrentUpdateException.class);
        assertThatThrownBy(() -> service.update(datasourceId, orgId, command(true, null), actorId, auditContext))
                .isInstanceOf(ChangeLedgerSettingsConcurrentUpdateException.class);
        assertThatThrownBy(() -> service.update(datasourceId, orgId, command(true, null), actorId, auditContext))
                .isInstanceOf(DataIntegrityViolationException.class);
        verifyNoInteractions(auditLogService);
    }

    @Test
    void anUnsupportedEngineCanBeStoredOffButNotEnabled() {
        datasourceIs(DbType.ORACLE);
        var service = service();

        assertThatThrownBy(() -> service.update(datasourceId, orgId, command(true, null), actorId, auditContext))
                .isInstanceOfSatisfying(ChangeLedgerUnsupportedEngineException.class,
                        ex -> assertThat(ex.dbType()).isEqualTo(DbType.ORACLE));
        verify(repository, never()).saveAndFlush(any());

        when(repository.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        assertThat(service.update(datasourceId, orgId, command(false, null), actorId, auditContext).enabled())
                .isFalse();
    }

    @Test
    void aFailedAuditWriteFailsTheSave() {
        datasourceIs(DbType.POSTGRESQL);
        when(repository.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        when(auditLogService.record(any())).thenThrow(new IllegalStateException("audit down"));

        assertThatThrownBy(() -> service().update(datasourceId, orgId, command(true, null), actorId, auditContext))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aSaveThatRollsBackAfterItsAuditRowIsRecordedAsReverted() {
        updateCompletingWith(TransactionSynchronization.STATUS_ROLLED_BACK, auditContext);

        var audit = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService, times(2)).record(audit.capture());
        assertThat(audit.getAllValues().getFirst().action())
                .isEqualTo(AuditAction.CHANGE_LEDGER_SETTINGS_UPDATED);
        assertThat(audit.getAllValues().get(1)).isEqualTo(new AuditEntry(
                AuditAction.CHANGE_LEDGER_SETTINGS_UPDATE_REVERTED, AuditResourceType.DATASOURCE,
                datasourceId, orgId, actorId,
                Map.of("attempted", Map.of("enabled", true, "max_rows", 2000, "retention_days", 90,
                        "reject_unrecordable", true)),
                "203.0.113.9", "test-agent"));
    }

    @Test
    void aRevertWithoutAnAuditContextIsRecordedWithoutAddress() {
        updateCompletingWith(TransactionSynchronization.STATUS_ROLLED_BACK, null);

        var audit = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService, times(2)).record(audit.capture());
        assertThat(audit.getAllValues().get(1).ipAddress()).isNull();
        assertThat(audit.getAllValues().get(1).userAgent()).isNull();
    }

    @Test
    void aCommittedSaveIsNotRecordedAsReverted() {
        updateCompletingWith(TransactionSynchronization.STATUS_COMMITTED, auditContext);

        verify(auditLogService, times(1)).record(any());
    }

    @Test
    void aCommitOfUnknownOutcomeIsLoggedAndWritesNoRevertedRow() {
        try (var logs = CapturedLogs.start()) {
            updateCompletingWith(TransactionSynchronization.STATUS_UNKNOWN, auditContext);

            assertThat(logs.text()).contains("unknown state", datasourceId.toString());
        }
        verify(auditLogService, times(1)).record(any());
    }

    @Test
    void aRevertThatCannotBeAuditedIsLoggedNotThrown() {
        when(auditLogService.record(any())).thenReturn(UUID.randomUUID())
                .thenThrow(new IllegalStateException("audit down"));

        try (var logs = CapturedLogs.start()) {
            updateCompletingWith(TransactionSynchronization.STATUS_ROLLED_BACK, auditContext);

            assertThat(logs.text()).contains("could not be audited", datasourceId.toString(), "audit down");
        }
        verify(auditLogService, times(2)).record(any());
    }

    private void updateCompletingWith(int status, RequestAuditContext context) {
        datasourceIs(DbType.POSTGRESQL);
        when(repository.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        TransactionSynchronizationManager.initSynchronization();
        try {
            service().update(datasourceId, orgId, command(true, null), actorId, context);
            TransactionSynchronizationManager.getSynchronizations().forEach(sync -> sync.afterCompletion(status));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
}
