package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.api.NotificationEmailMode;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.UserNotificationCategoryPreferenceEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.UserNotificationPreferenceEntity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EffectiveNotificationPreferencesTest {

    @Test
    void theDefaultIsWhatEverybodyGotBeforePreferencesExisted() {
        var preferences = EffectiveNotificationPreferences.DEFAULT;

        assertThat(preferences.zone()).isEqualTo(ZoneOffset.UTC);
        assertThat(preferences.digestHour()).isEqualTo(8);
        assertThat(preferences.categories()).containsOnlyKeys(NotificationCategory.values());
        assertThat(preferences.categories().values()).allSatisfy(choice -> {
            assertThat(choice.inApp()).isTrue();
            assertThat(choice.emailMode()).isEqualTo(NotificationEmailMode.IMMEDIATE);
            assertThat(choice.push()).isTrue();
            assertThat(choice.slackDm()).isFalse();
        });
        assertThat(preferences.isQuiet(Instant.parse("2026-12-31T03:00:00Z"))).isFalse();
    }

    @Test
    void storedRowsReplaceTheDefaultsOfTheirOwnCategoryOnly() {
        var row = new UserNotificationCategoryPreferenceEntity();
        row.setCategory(NotificationCategory.MY_REQUESTS);
        row.setInApp(false);
        row.setEmailMode(NotificationEmailMode.DAILY_DIGEST);
        row.setPush(false);
        row.setSlackDm(true);
        var entity = entity("Europe/Berlin", LocalTime.of(22, 0), LocalTime.of(7, 0));
        entity.setDigestHour((short) 17);

        var preferences = EffectiveNotificationPreferences.of(entity, List.of(row));

        assertThat(preferences.zone()).isEqualTo(ZoneId.of("Europe/Berlin"));
        assertThat(preferences.digestHour()).isEqualTo(17);
        assertThat(preferences.category(NotificationCategory.MY_REQUESTS)).isEqualTo(
                NotificationPreferenceFixtures.choice(NotificationCategory.MY_REQUESTS, false,
                        NotificationEmailMode.DAILY_DIGEST, false, true));
        assertThat(preferences.category(NotificationCategory.REVIEW_REQUESTS))
                .isEqualTo(NotificationCategories.defaults(NotificationCategory.REVIEW_REQUESTS));
    }

    @Test
    void theCategoriesCannotBeChanged() {
        assertThatThrownBy(() -> EffectiveNotificationPreferences.DEFAULT.categories().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @ParameterizedTest
    @CsvSource({
            // A window inside one day.
            "09:00, 17:00, 08:59:59, false",
            "09:00, 17:00, 09:00:00, true",
            "09:00, 17:00, 16:59:59, true",
            "09:00, 17:00, 17:00:00, false",
            // A window that wraps midnight.
            "22:00, 07:00, 21:59:59, false",
            "22:00, 07:00, 22:00:00, true",
            "22:00, 07:00, 00:00:00, true",
            "22:00, 07:00, 06:59:59, true",
            "22:00, 07:00, 07:00:00, false",
            "22:00, 07:00, 12:00:00, false",
            // Midnight as an end.
            "22:00, 00:00, 23:59:59, true",
            "22:00, 00:00, 00:00:00, false",
            // Not a window: the API refuses it, and it must not read as "always".
            "09:00, 09:00, 09:00:00, false",
            "09:00, 09:00, 15:00:00, false",
    })
    void theStartIsQuietAndTheEndIsNot(LocalTime start, LocalTime end, String time, boolean quiet) {
        var preferences = of(null, start, end);

        assertThat(preferences.isQuiet(Instant.parse("2026-12-31T" + time + "Z"))).isEqualTo(quiet);
    }

    @Test
    void theWindowIsInTheUsersOwnTimeZone() {
        var tokyo = of("Asia/Tokyo", LocalTime.of(22, 0), LocalTime.of(7, 0));

        // 22:30 and 07:30 in Tokyo.
        assertThat(tokyo.isQuiet(Instant.parse("2026-12-31T13:30:00Z"))).isTrue();
        assertThat(tokyo.isQuiet(Instant.parse("2026-12-31T22:30:00Z"))).isFalse();
    }

    /** Berlin moves from UTC+1 to UTC+2 at 01:00 UTC on 2027-03-28, and back on 2027-10-31. */
    @ParameterizedTest
    @CsvSource({
            "2027-03-27T06:30:00Z, false",
            "2027-03-28T04:59:59Z, true",
            "2027-03-28T05:00:00Z, false",
            "2027-10-31T05:59:59Z, true",
            "2027-10-31T06:00:00Z, false",
    })
    void theWindowFollowsTheClockThroughADaylightSavingChange(Instant now, boolean quiet) {
        assertThat(of("Europe/Berlin", LocalTime.of(22, 0), LocalTime.of(7, 0)).isQuiet(now))
                .isEqualTo(quiet);
    }

    @Test
    void aWindowInsideTheSkippedHourNeverStartsOnThatDay() {
        var preferences = of("Europe/Berlin", LocalTime.of(2, 15), LocalTime.of(2, 45));

        assertThat(preferences.isQuiet(Instant.parse("2027-03-28T00:59:59Z"))).isFalse();
        assertThat(preferences.isQuiet(Instant.parse("2027-03-28T01:20:00Z"))).isFalse();
    }

    @Test
    void aZoneThisRuntimeDoesNotKnowIsReadAsUtc() {
        var preferences = of("Mars/Olympus_Mons", LocalTime.of(9, 0), LocalTime.of(17, 0));

        assertThat(preferences.zone()).isEqualTo(ZoneOffset.UTC);
        assertThat(preferences.isQuiet(Instant.parse("2026-12-31T09:00:00Z"))).isTrue();
    }

    private static EffectiveNotificationPreferences of(String timezone, LocalTime start, LocalTime end) {
        return EffectiveNotificationPreferences.of(entity(timezone, start, end), List.of());
    }

    private static UserNotificationPreferenceEntity entity(String timezone, LocalTime start, LocalTime end) {
        var entity = new UserNotificationPreferenceEntity();
        entity.setTimezone(timezone);
        entity.setQuietHoursStart(start);
        entity.setQuietHoursEnd(end);
        return entity;
    }
}
