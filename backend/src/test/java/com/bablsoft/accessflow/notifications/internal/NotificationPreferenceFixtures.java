package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.api.NotificationEmailMode;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.api.UpdateNotificationPreferencesCommand.CategoryPreference;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/** Stored settings and notifications for the delivery tests (#1484). */
final class NotificationPreferenceFixtures {

    static final Instant NOON = Instant.parse("2026-12-31T12:00:00Z");

    private NotificationPreferenceFixtures() {
    }

    /** The real planner over {@code stored}, which a test may still add to; anybody else has the defaults. */
    static NotificationDeliveryPlanner planner(Map<UUID, EffectiveNotificationPreferences> stored) {
        var resolver = mock(NotificationPreferenceResolver.class);
        lenient().when(resolver.resolve(any())).thenAnswer(call -> call.<Collection<UUID>>getArgument(0).stream()
                .distinct()
                .collect(Collectors.toMap(Function.identity(),
                        id -> stored.getOrDefault(id, EffectiveNotificationPreferences.DEFAULT))));
        return new NotificationDeliveryPlanner(resolver);
    }

    static EffectiveNotificationPreferences with(CategoryPreference... choices) {
        return preferences(null, null, choices);
    }

    /** Quiet from 11:00 to 13:00 UTC, so {@link #NOON} is inside. */
    static EffectiveNotificationPreferences quietAtNoon(CategoryPreference... choices) {
        return preferences(LocalTime.of(11, 0), LocalTime.of(13, 0), choices);
    }

    /** Everything off in every category, and quiet at {@link #NOON}. */
    static EffectiveNotificationPreferences mutedAndQuiet() {
        return quietAtNoon(Arrays.stream(NotificationCategory.values())
                .map(category -> choice(category, false, NotificationEmailMode.OFF, false, false))
                .toArray(CategoryPreference[]::new));
    }

    static CategoryPreference choice(NotificationCategory category, boolean inApp,
                                     NotificationEmailMode emailMode, boolean push, boolean slackDm) {
        return new CategoryPreference(category, inApp, emailMode, push, slackDm);
    }

    static RecipientView recipient(UUID userId) {
        return new RecipientView(userId, userId + "@example.com", "User");
    }

    static NotificationContext context(NotificationEventType eventType, boolean emergencyAccess,
                                       List<RecipientView> recipients) {
        return new NotificationContext(
                eventType, UUID.randomUUID(),
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null,
                recipients, NOON, "en",
                null,
                null, null, null, null, null, null,
                null,
                null, null, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null,
                null,
                emergencyAccess);
    }

    private static EffectiveNotificationPreferences preferences(LocalTime start, LocalTime end,
                                                                CategoryPreference... choices) {
        return new EffectiveNotificationPreferences(ZoneOffset.UTC, start, end, 8, Arrays.stream(choices)
                .collect(Collectors.toMap(CategoryPreference::category, Function.identity())));
    }
}
