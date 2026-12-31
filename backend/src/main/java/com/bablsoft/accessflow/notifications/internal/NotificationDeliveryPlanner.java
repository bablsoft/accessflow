package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.DeliveryPlan.HeldEmail;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Applies each recipient's settings to one notification (#1484). It only takes a resolved recipient off
 * a personal delivery path. Who the recipients are, and who may review a request, is decided elsewhere
 * and never depends on a preference.
 */
@Component
@RequiredArgsConstructor
class NotificationDeliveryPlanner {

    private final NotificationPreferenceResolver preferenceResolver;

    DeliveryPlan plan(NotificationContext ctx, Instant now) {
        var recipients = ctx.recipients() == null ? List.<RecipientView>of() : ctx.recipients();
        var preferences = preferenceResolver.resolve(recipients.stream()
                .map(RecipientView::userId)
                .filter(Objects::nonNull)
                .toList());
        var mandatory = MandatoryNotifications.isMandatory(ctx);
        var category = NotificationCategories.of(ctx.eventType()).orElse(null);

        var inApp = new LinkedHashSet<UUID>();
        var emailNow = new ArrayList<RecipientView>();
        var emailHeld = new ArrayList<HeldEmail>();
        var push = new LinkedHashSet<UUID>();
        var slackDm = new LinkedHashSet<UUID>();
        for (var recipient : recipients) {
            var userId = recipient.userId();
            var preference = userId == null
                    ? EffectiveNotificationPreferences.DEFAULT
                    : preferences.get(userId);
            // Null only for an event without a category, which is always mandatory.
            var choice = category == null ? null : preference.category(category);
            var quiet = !mandatory && preference.isQuiet(now);

            if (mandatory) {
                emailNow.add(recipient);
            } else {
                switch (choice.emailMode()) {
                    case OFF -> { }
                    case DAILY_DIGEST -> emailHeld.add(new HeldEmail(recipient,
                            DigestSchedule.nextDigestAt(now, preference)));
                    case IMMEDIATE -> {
                        if (quiet) {
                            emailHeld.add(new HeldEmail(recipient,
                                    DigestSchedule.quietHoursEnd(now, preference)));
                        } else {
                            emailNow.add(recipient);
                        }
                    }
                }
            }
            if (userId == null) {
                continue;
            }
            if (mandatory || choice.inApp()) {
                inApp.add(userId);
            }
            if (mandatory || choice.push() && !quiet) {
                push.add(userId);
            }
            // Off unless the user asked for it, so a mandatory notification does not force it on.
            if (choice != null && choice.slackDm() && !quiet) {
                slackDm.add(userId);
            }
        }
        return new DeliveryPlan(inApp, emailNow, emailHeld, push, slackDm);
    }

    /**
     * The recipients who want the inbox row, for an event that is delivered nowhere else and so has no
     * {@link NotificationContext}.
     */
    Set<UUID> inAppRecipients(NotificationEventType eventType, Set<UUID> userIds) {
        var category = NotificationCategories.of(eventType)
                .filter(c -> !NotificationCategories.locked(c))
                .orElse(null);
        if (category == null) {
            return userIds;
        }
        var preferences = preferenceResolver.resolve(userIds);
        return userIds.stream()
                .filter(id -> preferences.get(id).category(category).inApp())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
