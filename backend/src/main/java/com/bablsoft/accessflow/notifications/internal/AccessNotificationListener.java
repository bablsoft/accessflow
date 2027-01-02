package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.access.api.AccessRequestLookupService;
import com.bablsoft.accessflow.access.api.AccessRequestView;
import com.bablsoft.accessflow.access.events.AccessGrantExpiredEvent;
import com.bablsoft.accessflow.access.events.AccessGrantRevokedEvent;
import com.bablsoft.accessflow.access.events.AccessRequestApprovedEvent;
import com.bablsoft.accessflow.access.events.AccessRequestRejectedEvent;
import com.bablsoft.accessflow.access.events.AccessRequestSubmittedEvent;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * Records in-app notifications for JIT access-request events: reviewers when a request is submitted,
 * and the requester on approval / rejection / expiry / revocation. Each persisted notification also
 * triggers a {@code notification.created} WebSocket push via {@code UserNotificationCreatedEvent}.
 *
 * <p>Reads access data through {@link AccessRequestLookupService} ({@code access.api}) so the
 * notifications module never reaches into {@code access.internal}. All failures are swallowed —
 * notification problems must never affect the access workflow.
 *
 * <p>No handler opens a transaction, for the reasons {@link NotificationListener} gives: each lookup and
 * the inbox write have one of their own.
 */
@Component
@RequiredArgsConstructor
@Slf4j
class AccessNotificationListener {

    private final AccessRequestLookupService accessRequestLookupService;
    private final UserNotificationService userNotificationService;
    private final ObjectMapper objectMapper;
    private final NotificationDeliveryPlanner deliveryPlanner;

    @Async
    @TransactionalEventListener
    void onAccessRequestSubmitted(AccessRequestSubmittedEvent event) {
        dispatch(event.accessRequestId(), NotificationEventType.ACCESS_REQUEST_SUBMITTED,
                view -> accessRequestLookupService.findReviewerRecipients(event.accessRequestId()));
    }

    @Async
    @TransactionalEventListener
    void onAccessRequestApproved(AccessRequestApprovedEvent event) {
        dispatch(event.accessRequestId(), NotificationEventType.ACCESS_REQUEST_APPROVED,
                requesterRecipient());
    }

    @Async
    @TransactionalEventListener
    void onAccessRequestRejected(AccessRequestRejectedEvent event) {
        dispatch(event.accessRequestId(), NotificationEventType.ACCESS_REQUEST_REJECTED,
                requesterRecipient());
    }

    @Async
    @TransactionalEventListener
    void onAccessGrantExpired(AccessGrantExpiredEvent event) {
        dispatch(event.accessRequestId(), NotificationEventType.ACCESS_GRANT_EXPIRED,
                requesterRecipient(), event.permissionRetained());
    }

    @Async
    @TransactionalEventListener
    void onAccessGrantRevoked(AccessGrantRevokedEvent event) {
        dispatch(event.accessRequestId(), NotificationEventType.ACCESS_GRANT_REVOKED,
                requesterRecipient(), event.permissionRetained());
    }

    private static Function<AccessRequestView, Set<UUID>> requesterRecipient() {
        return view -> Set.of(view.requesterId());
    }

    private void dispatch(UUID accessRequestId, NotificationEventType type,
                          Function<AccessRequestView, Set<UUID>> recipientResolver) {
        dispatch(accessRequestId, type, recipientResolver, false);
    }

    private void dispatch(UUID accessRequestId, NotificationEventType type,
                          Function<AccessRequestView, Set<UUID>> recipientResolver,
                          boolean permissionRetained) {
        try {
            var view = accessRequestLookupService.findById(accessRequestId).orElse(null);
            if (view == null) {
                log.debug("Skipping {} for unknown access request {}", type, accessRequestId);
                return;
            }
            var recipients = recipientResolver.apply(view);
            if (recipients == null || recipients.isEmpty()) {
                return;
            }
            var inApp = deliveryPlanner.inAppRecipients(type, recipients);
            if (inApp.isEmpty()) {
                return;
            }
            userNotificationService.recordForUsers(type, inApp, view.organizationId(), null, null,
                    null, buildPayload(view, permissionRetained));
        } catch (RuntimeException ex) {
            log.error("Access notification {} failed for request {}", type, accessRequestId, ex);
        }
    }

    private String buildPayload(AccessRequestView view, boolean permissionRetained) {
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("access_request_id", view.id().toString());
        payload.put("resource_kind", view.resourceKind().name());
        if (view.datasourceName() != null) {
            payload.put("datasource", view.datasourceName());
        }
        if (view.connectorName() != null) {
            payload.put("connector", view.connectorName());
        }
        if (view.requesterEmail() != null) {
            payload.put("requester", view.requesterEmail());
        }
        payload.put("requested_duration", view.requestedDuration());
        payload.put("status", view.status().name());
        if (view.expiresAt() != null) {
            payload.put("expires_at", view.expiresAt().toString());
        }
        if (permissionRetained) {
            payload.put("permission_retained", true);
        }
        return payload.toString();
    }
}
