package com.bablsoft.accessflow.notifications.internal;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Berlin moves to summer time on 2027-03-28 (02:00 to 03:00) and back on 2026-10-25 (03:00 to 02:00). */
class DigestScheduleTest {

    @Test
    void beforeTodaysDigestHourItIsToday() {
        assertThat(nextDigest("2026-12-31T06:59:59Z", at("UTC", 7))).isEqualTo("2026-12-31T07:00:00Z");
    }

    @Test
    void atAndAfterTodaysDigestHourItIsTomorrow() {
        assertThat(nextDigest("2026-12-31T07:00:00Z", at("UTC", 7))).isEqualTo("2027-01-01T07:00:00Z");
        assertThat(nextDigest("2026-12-31T23:00:00Z", at("UTC", 7))).isEqualTo("2027-01-01T07:00:00Z");
    }

    @Test
    void theHourAndTheDayAreTheUsersOwn() {
        assertThat(nextDigest("2026-12-31T12:00:00Z", at("America/New_York", 8)))
                .isEqualTo("2026-12-31T13:00:00Z");
        // Already 1 January in Tokyo.
        assertThat(nextDigest("2026-12-31T20:00:00Z", at("Asia/Tokyo", 8))).isEqualTo("2026-12-31T23:00:00Z");
    }

    @Test
    void aDigestHourThatTheClockSkipsMovesPastTheGap() {
        assertThat(nextDigest("2027-03-27T12:00:00Z", at("Europe/Berlin", 2))).isEqualTo("2027-03-28T01:00:00Z");
    }

    @Test
    void aDigestHourThatComesTwiceCountsOnce() {
        assertThat(nextDigest("2026-10-24T12:00:00Z", at("Europe/Berlin", 2))).isEqualTo("2026-10-25T00:00:00Z");
        assertThat(nextDigest("2026-10-25T00:30:00Z", at("Europe/Berlin", 2))).isEqualTo("2026-10-26T01:00:00Z");
    }

    @Test
    void aDigestHourInQuietHoursWaitsForTheirEnd() {
        assertThat(nextDigest("2026-12-31T12:00:00Z", quiet("UTC", 8, "22:00", "09:30")))
                .isEqualTo("2027-01-01T09:30:00Z");
        assertThat(nextDigest("2026-12-31T12:00:00Z", quiet("UTC", 23, "22:00", "09:30")))
                .isEqualTo("2027-01-01T09:30:00Z");
    }

    @Test
    void aDigestHourAtTheEndOfQuietHoursIsKept() {
        assertThat(nextDigest("2026-12-31T12:00:00Z", quiet("UTC", 7, "22:00", "07:00")))
                .isEqualTo("2027-01-01T07:00:00Z");
    }

    @Test
    void quietHoursEndOnTheSameDay() {
        assertThat(quietEnd("2026-12-31T12:00:00Z", quiet("UTC", 8, "11:00", "13:15")))
                .isEqualTo("2026-12-31T13:15:00Z");
    }

    @Test
    void quietHoursThatPassMidnightEndTheNextMorning() {
        var preferences = quiet("Europe/Berlin", 8, "22:00", "07:00");

        assertThat(quietEnd("2026-12-31T22:00:00Z", preferences)).isEqualTo("2027-01-01T06:00:00Z");
        assertThat(quietEnd("2027-01-01T03:00:00Z", preferences)).isEqualTo("2027-01-01T06:00:00Z");
    }

    @Test
    void anEndThatComesTwiceIsTheNextOne() {
        var preferences = quiet("Europe/Berlin", 8, "22:00", "02:30");

        assertThat(quietEnd("2026-10-25T00:10:00Z", preferences)).isEqualTo("2026-10-25T00:30:00Z");
        assertThat(quietEnd("2026-10-25T01:10:00Z", preferences)).isEqualTo("2026-10-25T01:30:00Z");
    }

    @Test
    void anEndThatTheClockSkipsMovesPastTheGap() {
        assertThat(quietEnd("2027-03-28T00:30:00Z", quiet("Europe/Berlin", 8, "22:00", "02:30")))
                .isEqualTo("2027-03-28T01:30:00Z");
    }

    private static Instant nextDigest(String now, EffectiveNotificationPreferences preferences) {
        return DigestSchedule.nextDigestAt(Instant.parse(now), preferences);
    }

    private static Instant quietEnd(String now, EffectiveNotificationPreferences preferences) {
        assertThat(preferences.isQuiet(Instant.parse(now))).isTrue();
        return DigestSchedule.quietHoursEnd(Instant.parse(now), preferences);
    }

    private static EffectiveNotificationPreferences at(String zone, int digestHour) {
        return new EffectiveNotificationPreferences(ZoneId.of(zone), null, null, digestHour, Map.of());
    }

    private static EffectiveNotificationPreferences quiet(String zone, int digestHour, String start, String end) {
        return new EffectiveNotificationPreferences(ZoneId.of(zone), LocalTime.parse(start),
                LocalTime.parse(end), digestHour, Map.of());
    }
}
