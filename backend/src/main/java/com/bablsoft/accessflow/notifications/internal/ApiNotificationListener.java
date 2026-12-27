package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.apigov.events.ApiConnectorBudgetExceededEvent;
import com.bablsoft.accessflow.apigov.events.ApiConnectorSecretStaleEvent;
import com.bablsoft.accessflow.apigov.events.ApiConnectorTokenFailureEvent;
import com.bablsoft.accessflow.apigov.events.ApiConnectorUnhealthyEvent;
import com.bablsoft.accessflow.apigov.events.ApiReviewEscalatedEvent;
import com.bablsoft.accessflow.apigov.events.ApiReviewNudgedEvent;
import com.bablsoft.accessflow.apigov.events.ApiRequestDecidedEvent;
import com.bablsoft.accessflow.apigov.events.ApiRequestReadyForReviewEvent;
import com.bablsoft.accessflow.apigov.events.ApiSchemaDriftDetectedEvent;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import lombok.RequiredArgsConstructor;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

/**
 * Fans out API-governance notifications (AF-500): a ready-for-review request alerts reviewers/admins;
 * an approved/executed/failed request alerts the submitter (break-glass executions alert admins);
 * a repeated OAuth2 token-fetch failure alerts org admins (the connector is effectively down), as do
 * a stored schema revision with drift findings and a connector flipping to UNHEALTHY (#895).
 * Delivery is best-effort and never blocks the request flow.
 */
@Component
@RequiredArgsConstructor
class ApiNotificationListener {

    private final NotificationDispatcher dispatcher;

    @ApplicationModuleListener
    void onReadyForReview(ApiRequestReadyForReviewEvent event) {
        dispatcher.dispatchApiRequest(NotificationEventType.API_REQUEST_SUBMITTED, event.apiRequestId());
    }

    @ApplicationModuleListener
    void onDecided(ApiRequestDecidedEvent event) {
        var type = mapStatus(event.status());
        if (type != null) {
            dispatcher.dispatchApiRequest(type, event.apiRequestId());
        }
    }

    @ApplicationModuleListener
    void onReviewEscalated(ApiReviewEscalatedEvent event) {
        dispatcher.dispatchApiRequest(NotificationEventType.REVIEW_ESCALATED, event.apiRequestId());
    }

    @ApplicationModuleListener
    void onReviewNudged(ApiReviewNudgedEvent event) {
        dispatcher.dispatchApiRequest(NotificationEventType.REVIEW_NUDGE, event.apiRequestId());
    }

    /**
     * Not an {@code @ApplicationModuleListener}: the token is fetched while an API call is being
     * sent, and a call is never sent inside a transaction, where an after-commit listener never
     * runs — {@code fallbackExecution} runs the handler anyway, off the calling thread. Only a
     * connection test fetches a token inside a transaction, and then the handler still waits for
     * the commit. It opens no transaction of its own, so no pooled connection is held while the
     * channels are delivered to.
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onConnectorTokenFailure(ApiConnectorTokenFailureEvent event) {
        dispatcher.dispatchApiConnector(NotificationEventType.API_CONNECTOR_OAUTH2_TOKEN_FAILED,
                event.connectorId(), null);
    }

    @ApplicationModuleListener
    void onSchemaDriftDetected(ApiSchemaDriftDetectedEvent event) {
        dispatcher.dispatchApiConnector(NotificationEventType.API_CONNECTOR_DRIFT,
                event.connectorId(), String.valueOf(event.findingCount()),
                // #1329: only an auto-accepted drift carries the flag; an ordinary one keeps its old shape.
                event.autoAccepted() ? Boolean.TRUE : null);
    }

    @ApplicationModuleListener
    void onConnectorUnhealthy(ApiConnectorUnhealthyEvent event) {
        dispatcher.dispatchApiConnector(NotificationEventType.API_CONNECTOR_UNHEALTHY,
                event.connectorId(), event.message());
    }

    @ApplicationModuleListener
    void onConnectorBudgetExceeded(ApiConnectorBudgetExceededEvent event) {
        dispatcher.dispatchApiConnector(NotificationEventType.API_CONNECTOR_BUDGET_EXCEEDED,
                event.connectorId(), units(event.spendMicros()) + " / " + units(event.budgetMicros()));
    }

    @ApplicationModuleListener
    void onConnectorSecretStale(ApiConnectorSecretStaleEvent event) {
        dispatcher.dispatchApiConnector(NotificationEventType.API_CONNECTOR_SECRET_STALE,
                event.connectorId(), rotatedOn(event.credentialsRotatedAt()));
    }

    /** The UTC calendar date the secrets were last rotated — a date is enough for a 90-day warning. */
    static String rotatedOn(Instant rotatedAt) {
        return rotatedAt == null ? null : LocalDate.ofInstant(rotatedAt, ZoneOffset.UTC).toString();
    }

    /** Micros of the connector's unlabelled accounting unit, rendered as a plain decimal. */
    static String units(long micros) {
        return BigDecimal.valueOf(micros, 6).stripTrailingZeros().toPlainString();
    }

    private static NotificationEventType mapStatus(QueryStatus status) {
        return switch (status) {
            case APPROVED -> NotificationEventType.API_REQUEST_APPROVED;
            case EXECUTED -> NotificationEventType.API_REQUEST_EXECUTED;
            case FAILED -> NotificationEventType.API_REQUEST_FAILED;
            default -> null;
        };
    }
}
