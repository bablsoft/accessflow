package com.bablsoft.accessflow.changeledger.internal;

import com.bablsoft.accessflow.changeledger.api.ChangeLedgerSettings;
import com.bablsoft.accessflow.changeledger.api.DataChangeEntryState;
import com.bablsoft.accessflow.changeledger.internal.persistence.entity.ChangeLedgerSettingsEntity;
import com.bablsoft.accessflow.changeledger.internal.persistence.entity.DataChangeEntryEntity;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.ChangeLedgerSettingsRepository;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.DataChangeEntryRepository;
import com.bablsoft.accessflow.proxy.api.DataChange;
import com.bablsoft.accessflow.proxy.api.DataChangePolicy;
import com.bablsoft.accessflow.proxy.api.DataChangeRecorder;
import com.bablsoft.accessflow.proxy.api.DataChangeSet;
import com.bablsoft.accessflow.proxy.api.UnrecordedDataChange;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Stores change sets in {@code data_change_entries}, one entry per statement. Every write commits on
 * its own ({@code REQUIRES_NEW}): a record that disappeared with the caller's transaction would
 * leave a committed customer change without one.
 */
@Service
@RequiredArgsConstructor
class DefaultDataChangeRecorder implements DataChangeRecorder {

    private final ChangeLedgerSettingsRepository settingsRepository;
    private final DataChangeEntryRepository entryRepository;
    private final DataChangeRowStore rowStore;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public Optional<DataChangePolicy> policyFor(UUID datasourceId) {
        return settingsRepository.findByDatasourceId(datasourceId)
                .filter(ChangeLedgerSettingsEntity::isEnabled)
                .map(settings -> new DataChangePolicy(settings.getMaxRows(),
                        settings.isRejectUnrecordable()));
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public UUID prepare(DataChangeSet changeSet) {
        var changeSetId = UUID.randomUUID();
        var now = clock.instant();
        // Fixed when recorded: a later change of the setting applies to later records only.
        var retentionDays = settingsRepository.findByDatasourceId(changeSet.datasourceId())
                .map(ChangeLedgerSettingsEntity::getRetentionDays)
                .orElse(ChangeLedgerSettings.DEFAULT_RETENTION_DAYS);
        var expiresAt = now.plus(Duration.ofDays(retentionDays));
        for (var change : changeSet.changes()) {
            var entry = entry(changeSetId, changeSet, now, expiresAt);
            describe(entry, change);
            // Flushed first: the chunks reference it.
            entryRepository.saveAndFlush(entry);
            rowStore.save(entry.getId(), change.rows());
        }
        for (var change : changeSet.unrecorded()) {
            var entry = entry(changeSetId, changeSet, now, expiresAt);
            describe(entry, change);
            entryRepository.save(entry);
        }
        return changeSetId;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void confirm(UUID changeSetId) {
        entryRepository.updateState(changeSetId, DataChangeEntryState.COMMITTED);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void discard(UUID changeSetId) {
        entryRepository.deleteInState(changeSetId, DataChangeEntryState.PENDING);
    }

    private static DataChangeEntryEntity entry(UUID changeSetId, DataChangeSet changeSet,
                                               Instant now, Instant expiresAt) {
        var entry = new DataChangeEntryEntity();
        entry.setId(UUID.randomUUID());
        entry.setChangeSetId(changeSetId);
        entry.setOrganizationId(changeSet.origin().organizationId());
        entry.setDatasourceId(changeSet.datasourceId());
        entry.setDbType(changeSet.dbType());
        switch (changeSet.origin().kind()) {
            case QUERY_REQUEST -> entry.setQueryRequestId(changeSet.origin().id());
            case REQUEST_GROUP_ITEM -> entry.setRequestGroupItemId(changeSet.origin().id());
        }
        entry.setCapturedAt(now);
        entry.setExpiresAt(expiresAt);
        return entry;
    }

    private static void describe(DataChangeEntryEntity entry, DataChange change) {
        entry.setStatementIndex(change.statementIndex());
        entry.setTableName(change.tableName());
        entry.setOperation(change.operation());
        entry.setRowCount(change.rows().size());
        entry.setAfterState(change.afterState());
        entry.setColumnNames(change.columns().stream()
                .map(DataChange.Column::name).toArray(String[]::new));
        entry.setPrimaryKeyColumns(change.primaryKeyColumns().toArray(String[]::new));
        entry.setMaskedColumns(change.columns().stream().filter(DataChange.Column::masked)
                .map(DataChange.Column::name).toArray(String[]::new));
    }

    private static void describe(DataChangeEntryEntity entry, UnrecordedDataChange change) {
        entry.setStatementIndex(change.statementIndex());
        entry.setTableName(change.tableName());
        entry.setOperation(change.operation());
        entry.setRowCount(change.affectedRows());
        entry.setUnrecordedReason(change.reason());
    }
}
