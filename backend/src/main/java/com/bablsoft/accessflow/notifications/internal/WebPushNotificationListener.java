package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.core.events.QueryReadyForReviewEvent;
import com.bablsoft.accessflow.core.events.QueryReviewStageAdvancedEvent;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.config.NotificationsProperties;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.PushSubscriptionRepository;
import com.bablsoft.accessflow.notifications.internal.push.WebPushMessage;
import com.bablsoft.accessflow.notifications.internal.push.WebPushSender;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Delivers a one-tap Web Push to every eligible reviewer when a query becomes ready for review
 * (AF-444). Runs alongside the channel-based {@code NotificationDispatcher} but on the per-user
 * subscription model: it resolves the same recipients the {@code QUERY_SUBMITTED} channel
 * notification would target, looks up each recipient's stored subscriptions, and pushes a deep
 * link to the {@code /reviews/{id}/decide} step-up landing. A recipient who turned push off, or is in
 * their quiet hours, is left out (#1484). Entirely best-effort — any failure is
 * logged and never affects the workflow transition. No handler opens a transaction, so none is held
 * while the push services answer.
 *
 * <p>Lives in {@code notifications.internal} (not {@code .push}) so it can reach the package-private
 * {@link NotificationContextBuilder} that already encapsulates recipient resolution.
 */
@Component
@RequiredArgsConstructor
@Slf4j
class WebPushNotificationListener {

    private final NotificationContextBuilder contextBuilder;
    private final PushSubscriptionRepository subscriptionRepository;
    private final WebPushSender webPushSender;
    private final NotificationsProperties properties;
    private final MessageSource messageSource;
    private final NotificationDeliveryPlanner deliveryPlanner;
    private final Clock clock;

    @Async
    @TransactionalEventListener
    void onQueryReadyForReview(QueryReadyForReviewEvent event) {
        push(event.queryRequestId(), () -> contextBuilder
                .build(NotificationEventType.QUERY_SUBMITTED, event.queryRequestId(), null, null, null));
    }

    /** #1365: the next stage's approvers get the same review-request push when a stage completes. */
    @Async
    @TransactionalEventListener
    void onReviewStageAdvanced(QueryReviewStageAdvancedEvent event) {
        push(event.queryRequestId(), () -> contextBuilder
                .buildStageAdvanced(event.queryRequestId(), event.completedStage()));
    }

    private void push(UUID queryRequestId, Supplier<Optional<NotificationContext>> contextSupplier) {
        try {
            var context = contextSupplier.get().orElse(null);
            if (context == null || context.recipients().isEmpty()) {
                return;
            }
            var recipientIds = List.copyOf(deliveryPlanner.plan(context, clock.instant()).push());
            if (recipientIds.isEmpty()) {
                return;
            }
            var subscriptions = subscriptionRepository.findByUserIdIn(recipientIds);
            if (subscriptions.isEmpty()) {
                return;
            }
            webPushSender.sendAll(subscriptions, toMessage(context));
        } catch (RuntimeException ex) {
            log.error("Web Push fan-out failed for query {}", queryRequestId, ex);
        }
    }

    private WebPushMessage toMessage(NotificationContext context) {
        var locale = context.locale() != null ? Locale.forLanguageTag(context.locale()) : Locale.ENGLISH;
        var title = messageSource.getMessage("push.review_request.title",
                new Object[]{context.datasourceName()}, locale);
        var line = messageSource.getMessage("push.review_request.body",
                new Object[]{context.submitterDisplayName()}, locale);
        var body = context.sqlPreview200() != null && !context.sqlPreview200().isBlank()
                ? line + "\n" + context.sqlPreview200()
                : line;
        return new WebPushMessage(title, body, decideUrl(context.queryRequestId().toString()),
                context.queryRequestId());
    }

    private String decideUrl(String queryId) {
        var base = properties.publicBaseUrl().toString();
        var trimmed = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return trimmed + "/reviews/" + queryId + "/decide";
    }
}
