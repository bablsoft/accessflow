package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.deploygov.api.DeploymentOutcome;
import com.bablsoft.accessflow.deploygov.events.DeploymentBreakGlassExecutedEvent;
import com.bablsoft.accessflow.deploygov.events.DeploymentDecidedEvent;
import com.bablsoft.accessflow.deploygov.events.DeploymentOutcomeReportedEvent;
import com.bablsoft.accessflow.deploygov.events.DeploymentReviewEscalatedEvent;
import com.bablsoft.accessflow.deploygov.events.DeploymentReviewNudgedEvent;
import com.bablsoft.accessflow.deploygov.events.DeploymentStatusChangedEvent;
import com.bablsoft.accessflow.deploygov.events.DeploymentVerificationFailedEvent;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Fans out deployment-governance notifications (#695, epic #682). {@code DEPLOYMENT_SUBMITTED}
 * deliberately fires on the {@code PENDING_REVIEW} transition rather than on
 * {@code DeploymentSubmittedEvent}: reviewers are only alerted when human action is needed, so a
 * deployment that a routing policy auto-decides never pings them. A decided deployment alerts the
 * submitter ({@code TIMED_OUT} folds into {@code DEPLOYMENT_REJECTED} with its
 * {@code review_timeout} reason); a {@code FAILED} or {@code ROLLED_BACK} outcome alerts the
 * reviewers who approved it; a breached post-deployment verification (#1026) alerts those approvers
 * plus the submitter; a break-glass release alerts every org admin; an idle review is
 * escalated / nudged via the shared {@code REVIEW_ESCALATED} / {@code REVIEW_NUDGE} types (#985).
 * Break-glass publishes no {@code DeploymentDecidedEvent}, so the submitter never self-notifies on
 * that path. Delivery is best-effort and never blocks the deployment flow. No handler opens a
 * transaction; see {@link NotificationListener}.
 */
@Component
@RequiredArgsConstructor
class DeploymentNotificationListener {

    private final NotificationDispatcher dispatcher;

    @Async
    @TransactionalEventListener
    void onStatusChanged(DeploymentStatusChangedEvent event) {
        if (event.newStatus() == QueryStatus.PENDING_REVIEW) {
            dispatcher.dispatchDeployment(NotificationEventType.DEPLOYMENT_SUBMITTED,
                    event.deploymentRequestId(), null, null);
        }
    }

    @Async
    @TransactionalEventListener
    void onDecided(DeploymentDecidedEvent event) {
        var type = mapStatus(event.status());
        if (type != null) {
            dispatcher.dispatchDeployment(type, event.deploymentRequestId(), null, event.reason());
        }
    }

    @Async
    @TransactionalEventListener
    void onOutcomeReported(DeploymentOutcomeReportedEvent event) {
        if (event.outcome() == DeploymentOutcome.FAILED
                || event.outcome() == DeploymentOutcome.ROLLED_BACK) {
            dispatcher.dispatchDeployment(NotificationEventType.DEPLOYMENT_OUTCOME_FAILED,
                    event.deploymentRequestId(), event.outcome(), null);
        }
    }

    // #1026: the breached check rides in the decision-reason slot.
    @Async
    @TransactionalEventListener
    void onVerificationFailed(DeploymentVerificationFailedEvent event) {
        dispatcher.dispatchDeployment(NotificationEventType.DEPLOYMENT_VERIFICATION_FAILED,
                event.deploymentRequestId(), null, event.detail());
    }

    @Async
    @TransactionalEventListener
    void onBreakGlassExecuted(DeploymentBreakGlassExecutedEvent event) {
        dispatcher.dispatchDeployment(NotificationEventType.DEPLOYMENT_BREAK_GLASS_EXECUTED,
                event.deploymentRequestId(), null, null);
    }

    // #985: reuse the #622 event types rather than adding deployment-specific ones; the context
    // builder resolves recipients (undecided reviewers, plus admins on escalation).
    @Async
    @TransactionalEventListener
    void onReviewEscalated(DeploymentReviewEscalatedEvent event) {
        dispatcher.dispatchDeployment(NotificationEventType.REVIEW_ESCALATED,
                event.deploymentRequestId(), null, null);
    }

    @Async
    @TransactionalEventListener
    void onReviewNudged(DeploymentReviewNudgedEvent event) {
        dispatcher.dispatchDeployment(NotificationEventType.REVIEW_NUDGE,
                event.deploymentRequestId(), null, null);
    }

    private static NotificationEventType mapStatus(QueryStatus status) {
        return switch (status) {
            case APPROVED -> NotificationEventType.DEPLOYMENT_APPROVED;
            // A timeout is a rejection from the submitter's perspective; the reason
            // ("review_timeout") rides along so renderers can say why.
            case REJECTED, TIMED_OUT -> NotificationEventType.DEPLOYMENT_REJECTED;
            default -> null;
        };
    }
}
