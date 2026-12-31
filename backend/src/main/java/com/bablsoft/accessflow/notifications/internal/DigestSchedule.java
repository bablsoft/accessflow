package com.bablsoft.accessflow.notifications.internal;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;

/** When a held email may be sent (#1485), on the recipient's own clock. */
final class DigestSchedule {

    private DigestSchedule() {
    }

    /** The next digest hour strictly after {@code now}, or the end of the quiet hours it falls into. */
    static Instant nextDigestAt(Instant now, EffectiveNotificationPreferences preferences) {
        var today = now.atZone(preferences.zone()).toLocalDate();
        var hour = LocalTime.of(preferences.digestHour(), 0);
        // A local time that a clock change skips resolves to the time after the gap.
        var next = ZonedDateTime.of(today, hour, preferences.zone());
        if (!next.toInstant().isAfter(now)) {
            next = ZonedDateTime.of(today.plusDays(1), hour, preferences.zone());
        }
        var digest = next.toInstant();
        return preferences.isQuiet(digest) ? quietHoursEnd(digest, preferences) : digest;
    }

    /** The end of the quiet hours that {@code now} is in. */
    static Instant quietHoursEnd(Instant now, EffectiveNotificationPreferences preferences) {
        var today = now.atZone(preferences.zone()).toLocalDate();
        var end = ZonedDateTime.of(today, preferences.quietHoursEnd(), preferences.zone());
        if (!end.toInstant().isAfter(now)) {
            // When the clocks go back the end can come twice, and only the first may have passed.
            end = end.withLaterOffsetAtOverlap();
        }
        if (!end.toInstant().isAfter(now)) {
            end = ZonedDateTime.of(today.plusDays(1), preferences.quietHoursEnd(), preferences.zone());
        }
        return end.toInstant();
    }
}
