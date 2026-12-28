package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.attestation.events.AttestationCampaignOpenedEvent;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.events.QueryReviewEscalatedEvent;
import com.bablsoft.accessflow.core.events.QueryReviewNudgedEvent;
import com.bablsoft.accessflow.core.events.QueryReviewStageAdvancedEvent;
import com.bablsoft.accessflow.core.events.AiAnalysisCompletedEvent;
import com.bablsoft.accessflow.access.events.GrantStaleEvent;
import com.bablsoft.accessflow.compliance.events.SensitiveResultExportedEvent;
import com.bablsoft.accessflow.core.events.AnomalyDetectedEvent;
import com.bablsoft.accessflow.core.events.QueryAutoApprovedEvent;
import com.bablsoft.accessflow.core.events.QueryAutoRejectedEvent;
import com.bablsoft.accessflow.core.events.QueryReadyForReviewEvent;
import com.bablsoft.accessflow.core.events.QueryTimedOutEvent;
import com.bablsoft.accessflow.dashboard.events.WeeklyDigestReadyEvent;
import com.bablsoft.accessflow.lifecycle.events.ErasureRequestApprovedEvent;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.workflow.events.BreakGlassExecutedEvent;
import com.bablsoft.accessflow.workflow.events.QueryApprovedEvent;
import com.bablsoft.accessflow.workflow.events.QueryExecutedEvent;
import com.bablsoft.accessflow.workflow.events.QueryRejectedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.UUID;

/**
 * Bridges workflow / AI events to {@link NotificationDispatcher}. Each handler swallows runtime
 * failures so notification problems can never affect query workflow state — the workflow module
 * already committed before these listeners fire.
 *
 * <p>No handler opens a transaction, so none is an {@code @ApplicationModuleListener}. The
 * dispatcher writes the recipients' inbox rows and then calls the channels; inside a handler-wide
 * transaction, an exception that crosses a transactional method on the way marks it rollback-only
 * even when it is caught, and the rows are rolled back with it. The transaction would also hold a
 * pooled connection while the channels answer. A handler that waits for a commit stays
 * {@code @Async}: run inside the after-commit callback, its writes would join the transaction that
 * has just committed and never be committed themselves.
 * {@code NotificationHandlerTransactionTest} fails for either mistake.
 */
@Component
@RequiredArgsConstructor
@Slf4j
class NotificationListener {

    private final NotificationDispatcher dispatcher;

    @Async
    @TransactionalEventListener
    void onQueryReadyForReview(QueryReadyForReviewEvent event) {
        safeDispatch(NotificationEventType.QUERY_SUBMITTED, event.queryRequestId(),
                null, null, null);
        // A populated matched-policy pair means a routing policy (ESCALATE / REQUIRE_APPROVALS,
        // AF-446) raised the approval bar — surface it as a distinct escalation event (AF-453).
        // The external decision hook (#945) raises it the same way, with a hook id instead.
        if ((event.matchedPolicyId() != null || event.decisionHookId() != null)
                && event.effectiveMinApprovals() != null) {
            safeDispatch(NotificationEventType.QUERY_ESCALATED, event.queryRequestId(),
                    null, null, null);
        }
    }

    @Async
    @TransactionalEventListener
    void onReviewEscalated(QueryReviewEscalatedEvent event) {
        safeDispatch(NotificationEventType.REVIEW_ESCALATED, event.queryRequestId(),
                null, null, null);
    }

    @Async
    @TransactionalEventListener
    void onReviewNudged(QueryReviewNudgedEvent event) {
        safeDispatch(NotificationEventType.REVIEW_NUDGE, event.queryRequestId(),
                null, null, null);
    }

    @Async
    @TransactionalEventListener
    void onReviewStageAdvanced(QueryReviewStageAdvancedEvent event) {
        try {
            dispatcher.dispatchStageAdvanced(event.queryRequestId(), event.completedStage());
        } catch (RuntimeException ex) {
            log.error("Notification dispatch failed for event {} on query {}",
                    NotificationEventType.REVIEW_STAGE_ADVANCED, event.queryRequestId(), ex);
        }
    }

    /**
     * A bulk decision ({@code DefaultReviewService.bulkDecide}) decides each row with no
     * transaction of its own, where an after-commit listener never runs — {@code fallbackExecution}
     * runs the handler anyway.
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onQueryApproved(QueryApprovedEvent event) {
        safeDispatch(NotificationEventType.QUERY_APPROVED, event.queryRequestId(),
                event.reviewerId(), null, null);
    }

    @Async
    @TransactionalEventListener
    void onQueryAutoApproved(QueryAutoApprovedEvent event) {
        safeDispatch(NotificationEventType.QUERY_APPROVED, event.queryRequestId(),
                null, null, null);
    }

    /** A bulk decision rejects with no transaction too; see {@link #onQueryApproved}. */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onQueryRejected(QueryRejectedEvent event) {
        safeDispatch(NotificationEventType.QUERY_REJECTED, event.queryRequestId(),
                event.reviewerId(), null, null);
    }

    @Async
    @TransactionalEventListener
    void onQueryAutoRejected(QueryAutoRejectedEvent event) {
        safeDispatch(NotificationEventType.QUERY_REJECTED, event.queryRequestId(),
                null, null, null);
    }

    @Async
    @TransactionalEventListener
    void onQueryTimedOut(QueryTimedOutEvent event) {
        safeDispatch(NotificationEventType.REVIEW_TIMEOUT, event.queryRequestId(),
                null, null, event.approvalTimeoutHours());
    }

    @Async
    @TransactionalEventListener
    void onAiCompleted(AiAnalysisCompletedEvent event) {
        if (event.riskLevel() != RiskLevel.CRITICAL) {
            return;
        }
        safeDispatch(NotificationEventType.AI_HIGH_RISK, event.queryRequestId(),
                null, null, null);
    }

    @Async
    @TransactionalEventListener
    void onBreakGlassExecuted(BreakGlassExecutedEvent event) {
        safeDispatch(NotificationEventType.BREAK_GLASS_EXECUTED, event.queryRequestId(),
                null, null, null);
    }

    /**
     * Result delivery for recurring occurrences (#627). A plain {@link EventListener}, NOT an
     * {@code @ApplicationModuleListener}: {@link QueryExecutedEvent} is published outside any
     * transaction, so an AFTER_COMMIT listener would silently never fire (the
     * {@code QuerySnapshotListener} Javadoc documents the same trap). Only occurrence rows
     * ({@code recurringParentId != null}) are dispatched — one-off executions notify nobody,
     * matching the deferred row in docs/08-notifications.md.
     */
    @EventListener
    void onQueryExecuted(QueryExecutedEvent event) {
        if (event.recurringParentId() == null) {
            return;
        }
        try {
            dispatcher.dispatchQueryExecuted(event.queryRequestId(), event.finalStatus(),
                    event.rowsAffected(), event.durationMs());
        } catch (RuntimeException ex) {
            log.error("Notification dispatch failed for QUERY_EXECUTED on query {}",
                    event.queryRequestId(), ex);
        }
    }

    /**
     * Sensitive result export (#626). A plain {@link EventListener}, NOT an
     * {@code @ApplicationModuleListener}: {@link SensitiveResultExportedEvent} is published from
     * the export pipeline outside any transaction, so an AFTER_COMMIT listener would silently
     * never fire (the {@code QuerySnapshotListener} Javadoc documents the same trap).
     */
    @EventListener
    void onSensitiveResultExported(SensitiveResultExportedEvent event) {
        try {
            dispatcher.dispatchSensitiveResultExported(event);
        } catch (RuntimeException ex) {
            log.error("Notification dispatch failed for SENSITIVE_RESULT_EXPORTED on query {}",
                    event.queryRequestId(), ex);
        }
    }

    /**
     * Behavioural anomaly (UBA, AF-383). The detection pass publishes {@link AnomalyDetectedEvent}
     * with no transaction, where an after-commit listener never runs — {@code fallbackExecution}
     * runs the handler anyway. It stays {@code @Async} so channel delivery never runs on the
     * detection thread.
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onAnomalyDetected(AnomalyDetectedEvent event) {
        try {
            dispatcher.dispatchAnomaly(event.anomalyId(), event.organizationId());
        } catch (RuntimeException ex) {
            log.error("Notification dispatch failed for anomaly {}", event.anomalyId(), ex);
        }
    }

    @Async
    @TransactionalEventListener
    void onGrantStale(GrantStaleEvent event) {
        try {
            dispatcher.dispatchGrantStale(event);
        } catch (RuntimeException ex) {
            log.error("Notification dispatch failed for stale grant summary {}",
                    event.summaryId(), ex);
        }
    }

    @Async
    @TransactionalEventListener
    void onWeeklyDigestReady(WeeklyDigestReadyEvent event) {
        try {
            dispatcher.dispatchWeeklyDigest(event);
        } catch (RuntimeException ex) {
            log.error("Notification dispatch failed for weekly digest of user {}", event.userId(), ex);
        }
    }

    @Async
    @TransactionalEventListener
    void onAttestationCampaignOpened(AttestationCampaignOpenedEvent event) {
        try {
            dispatcher.dispatchAttestationCampaignOpened(event.campaignId(),
                    event.organizationId());
        } catch (RuntimeException ex) {
            log.error("Notification dispatch failed for attestation campaign {}",
                    event.campaignId(), ex);
        }
    }

    @Async
    @TransactionalEventListener
    void onErasureApproved(ErasureRequestApprovedEvent event) {
        try {
            dispatcher.dispatchErasureApproved(event);
        } catch (RuntimeException ex) {
            log.error("Notification dispatch failed for approved erasure {}", event.requestId(), ex);
        }
    }

    private void safeDispatch(NotificationEventType type, UUID queryRequestId,
                              UUID reviewerUserId, String reviewerComment,
                              Integer approvalTimeoutHours) {
        try {
            dispatcher.dispatch(type, queryRequestId, reviewerUserId, reviewerComment,
                    approvalTimeoutHours);
        } catch (RuntimeException ex) {
            log.error("Notification dispatch failed for event {} on query {}",
                    type, queryRequestId, ex);
        }
    }
}
