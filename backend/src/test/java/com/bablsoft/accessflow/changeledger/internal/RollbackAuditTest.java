package com.bablsoft.accessflow.changeledger.internal;

import com.bablsoft.accessflow.CapturedLogs;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RollbackAuditTest {

    @Mock private AuditLogService auditLogService;

    private final UUID datasourceId = UUID.randomUUID();
    private final AuditEntry reverted = new AuditEntry(AuditAction.DATA_CHANGE_VALUES_PURGE_REVERTED,
            AuditResourceType.DATASOURCE, datasourceId, UUID.randomUUID(), UUID.randomUUID(), Map.of(),
            null, null);

    private void completeWith(int status) {
        TransactionSynchronizationManager.initSynchronization();
        try {
            RollbackAudit.onRollback(auditLogService, reverted, "Purge");
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(sync -> sync.afterCompletion(status));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void aRollbackIsRecorded() {
        completeWith(TransactionSynchronization.STATUS_ROLLED_BACK);

        verify(auditLogService).record(reverted);
    }

    @Test
    void aCommitIsNot() {
        completeWith(TransactionSynchronization.STATUS_COMMITTED);

        verifyNoInteractions(auditLogService);
    }

    @Test
    void anUnknownOutcomeIsOnlyLogged() {
        try (var logs = CapturedLogs.start()) {
            completeWith(TransactionSynchronization.STATUS_UNKNOWN);

            assertThat(logs.text()).contains("Purge", "unknown state", datasourceId.toString());
        }
        verifyNoInteractions(auditLogService);
    }

    @Test
    void aFailedWriteIsLoggedNotThrown() {
        when(auditLogService.record(any())).thenThrow(new IllegalStateException("audit down"));

        try (var logs = CapturedLogs.start()) {
            completeWith(TransactionSynchronization.STATUS_ROLLED_BACK);

            assertThat(logs.text()).contains("could not be audited", "audit down");
        }
    }

    @Test
    void withoutATransactionThereIsNothingToWaitFor() {
        RollbackAudit.onRollback(auditLogService, reverted, "Purge");

        verifyNoInteractions(auditLogService);
    }
}
