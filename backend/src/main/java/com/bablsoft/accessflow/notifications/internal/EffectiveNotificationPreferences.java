package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.api.UpdateNotificationPreferencesCommand.CategoryPreference;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.UserNotificationCategoryPreferenceEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.UserNotificationPreferenceEntity;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** One user's stored settings with every gap filled by its default (#1484). */
record EffectiveNotificationPreferences(ZoneId zone, LocalTime quietHoursStart, LocalTime quietHoursEnd,
                                        int digestHour,
                                        Map<NotificationCategory, CategoryPreference> categories) {

    /** A user who never saved anything: what everybody got before preferences existed. */
    static final EffectiveNotificationPreferences DEFAULT =
            of(new UserNotificationPreferenceEntity(), List.of());

    EffectiveNotificationPreferences {
        var filled = new EnumMap<NotificationCategory, CategoryPreference>(NotificationCategory.class);
        for (var category : NotificationCategory.values()) {
            var stored = categories.get(category);
            filled.put(category, stored != null ? stored : NotificationCategories.defaults(category));
        }
        categories = Collections.unmodifiableMap(filled);
    }

    static EffectiveNotificationPreferences of(UserNotificationPreferenceEntity preference,
                                               Collection<UserNotificationCategoryPreferenceEntity> rows) {
        var choices = new EnumMap<NotificationCategory, CategoryPreference>(NotificationCategory.class);
        rows.forEach(row -> choices.put(row.getCategory(),
                DefaultNotificationPreferenceService.toChoice(row)));
        return new EffectiveNotificationPreferences(zone(preference.getTimezone()),
                preference.getQuietHoursStart(), preference.getQuietHoursEnd(), preference.getDigestHour(),
                choices);
    }

    CategoryPreference category(NotificationCategory category) {
        return categories.get(category);
    }

    /** The start belongs to the window and the end does not. A window may wrap midnight. */
    boolean isQuiet(Instant now) {
        if (quietHoursStart == null || quietHoursEnd == null || quietHoursStart.equals(quietHoursEnd)) {
            return false;
        }
        var time = now.atZone(zone).toLocalTime();
        var started = !time.isBefore(quietHoursStart);
        var notEnded = time.isBefore(quietHoursEnd);
        return quietHoursStart.isBefore(quietHoursEnd) ? started && notEnded : started || notEnded;
    }

    /** The API stores only known zones, but a later time zone database may drop one. */
    private static ZoneId zone(String timezone) {
        if (timezone == null) {
            return ZoneOffset.UTC;
        }
        try {
            return ZoneId.of(timezone);
        } catch (DateTimeException ex) {
            return ZoneOffset.UTC;
        }
    }
}
