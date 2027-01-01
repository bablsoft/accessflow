package com.bablsoft.accessflow.changeledger.internal;

import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Answers an audit row whose change then rolled back. The audit log is append-only and commits on
 * its own connection, so the row written before the commit cannot be taken back. A commit reported
 * as unknown writes no row, since either answer could be false; it is logged. A connection lost
 * during {@code COMMIT} is reported as a rollback, although the server may have committed: the stored
 * data decides then, not the row.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
@Slf4j
final class RollbackAudit {

    /** Records {@code reverted} if the current transaction rolls back; {@code change} names it in logs. */
    static void onRollback(AuditLogService auditLogService, AuditEntry reverted, String change) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_UNKNOWN) {
                    log.error("{} for datasource {} by user {} ended in an unknown state after its audit "
                            + "row was written; check whether the change took effect",
                            change, reverted.resourceId(), reverted.actorId());
                    return;
                }
                if (status != STATUS_ROLLED_BACK) {
                    return;
                }
                try {
                    auditLogService.record(reverted);
                } catch (RuntimeException ex) {
                    // Nothing can be rolled back any more; the caller already sees the failure.
                    log.error("{} for datasource {} rolled back after its audit row was written, and the "
                            + "revert could not be audited", change, reverted.resourceId(), ex);
                }
            }
        });
    }
}
