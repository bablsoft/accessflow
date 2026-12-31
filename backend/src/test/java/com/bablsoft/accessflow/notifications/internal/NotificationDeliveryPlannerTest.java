package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.DeliveryPlan.HeldEmail;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.bablsoft.accessflow.notifications.api.NotificationCategory.MY_REQUESTS;
import static com.bablsoft.accessflow.notifications.api.NotificationEmailMode.DAILY_DIGEST;
import static com.bablsoft.accessflow.notifications.api.NotificationEmailMode.IMMEDIATE;
import static com.bablsoft.accessflow.notifications.api.NotificationEmailMode.OFF;
import static com.bablsoft.accessflow.notifications.api.NotificationEventType.API_REQUEST_EXECUTED;
import static com.bablsoft.accessflow.notifications.api.NotificationEventType.QUERY_APPROVED;
import static com.bablsoft.accessflow.notifications.internal.NotificationPreferenceFixtures.NOON;
import static com.bablsoft.accessflow.notifications.internal.NotificationPreferenceFixtures.choice;
import static com.bablsoft.accessflow.notifications.internal.NotificationPreferenceFixtures.context;
import static com.bablsoft.accessflow.notifications.internal.NotificationPreferenceFixtures.mutedAndQuiet;
import static com.bablsoft.accessflow.notifications.internal.NotificationPreferenceFixtures.quietAtNoon;
import static com.bablsoft.accessflow.notifications.internal.NotificationPreferenceFixtures.recipient;
import static com.bablsoft.accessflow.notifications.internal.NotificationPreferenceFixtures.with;
import static org.assertj.core.api.Assertions.assertThat;

class NotificationDeliveryPlannerTest {

    private static final Instant TOMORROW_AT_EIGHT = Instant.parse("2027-01-01T08:00:00Z");
    private static final Instant END_OF_QUIET_HOURS = Instant.parse("2026-12-31T13:00:00Z");

    private final Map<UUID, EffectiveNotificationPreferences> stored = new HashMap<>();
    private final NotificationDeliveryPlanner planner = NotificationPreferenceFixtures.planner(stored);

    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @ParameterizedTest
    @EnumSource(NotificationEventType.class)
    void withNothingStoredEverybodyGetsWhatTheyAlwaysGot(NotificationEventType eventType) {
        var plan = plan(eventType, false, alice, bob);

        assertThat(plan.inApp()).containsExactly(alice, bob);
        assertThat(plan.emailNow()).containsExactly(recipient(alice), recipient(bob));
        assertThat(plan.emailHeld()).isEmpty();
        assertThat(plan.push()).containsExactly(alice, bob);
        assertThat(plan.slackDm()).isEmpty();
    }

    @Test
    void aSwitchedOffBellRemovesOnlyTheBell() {
        stored.put(alice, with(choice(MY_REQUESTS, false, IMMEDIATE, true, false)));

        var plan = plan(QUERY_APPROVED, false, alice);

        assertThat(plan.inApp()).isEmpty();
        assertThat(plan.emailNow()).containsExactly(recipient(alice));
        assertThat(plan.push()).containsExactly(alice);
    }

    @Test
    void aSwitchedOffPushRemovesOnlyThePush() {
        stored.put(alice, with(choice(MY_REQUESTS, true, IMMEDIATE, false, false)));

        var plan = plan(QUERY_APPROVED, false, alice);

        assertThat(plan.push()).isEmpty();
        assertThat(plan.inApp()).containsExactly(alice);
        assertThat(plan.emailNow()).containsExactly(recipient(alice));
    }

    @Test
    void emailOffIsNeitherSentNorHeld() {
        stored.put(alice, with(choice(MY_REQUESTS, true, OFF, true, false)));

        var plan = plan(QUERY_APPROVED, false, alice);

        assertThat(plan.emailNow()).isEmpty();
        assertThat(plan.emailHeld()).isEmpty();
        assertThat(plan.inApp()).containsExactly(alice);
    }

    @Test
    void aDigestedEmailIsHeldForTheDigestInAndOutOfQuietHours() {
        stored.put(alice, with(choice(MY_REQUESTS, true, DAILY_DIGEST, true, false)));
        stored.put(bob, quietAtNoon(choice(MY_REQUESTS, true, DAILY_DIGEST, true, false)));

        var plan = plan(QUERY_APPROVED, false, alice, bob);

        assertThat(plan.emailNow()).isEmpty();
        assertThat(plan.emailHeld()).containsExactly(
                new HeldEmail(recipient(alice), TOMORROW_AT_EIGHT),
                new HeldEmail(recipient(bob), TOMORROW_AT_EIGHT));
    }

    @Test
    void quietHoursHoldTheEmailDropPushAndSlackAndKeepTheBell() {
        stored.put(alice, quietAtNoon(choice(MY_REQUESTS, true, IMMEDIATE, true, true)));

        var plan = plan(QUERY_APPROVED, false, alice);

        assertThat(plan.inApp()).containsExactly(alice);
        assertThat(plan.emailNow()).isEmpty();
        assertThat(plan.emailHeld())
                .containsExactly(new HeldEmail(recipient(alice), END_OF_QUIET_HOURS));
        assertThat(plan.push()).isEmpty();
        assertThat(plan.slackDm()).isEmpty();
    }

    @Test
    void outsideQuietHoursTheSlackMessageFollowsItsSwitch() {
        stored.put(alice, with(choice(MY_REQUESTS, true, IMMEDIATE, true, true)));

        assertThat(plan(QUERY_APPROVED, false, alice, bob).slackDm()).containsExactly(alice);
    }

    @Test
    void aChoiceForAnotherCategoryDoesNotCount() {
        stored.put(alice, with(choice(NotificationCategory.REVIEW_REQUESTS, false, OFF, false, true)));

        var plan = plan(QUERY_APPROVED, false, alice);

        assertThat(plan.inApp()).containsExactly(alice);
        assertThat(plan.emailNow()).containsExactly(recipient(alice));
        assertThat(plan.push()).containsExactly(alice);
        assertThat(plan.slackDm()).isEmpty();
    }

    @Test
    void eachRecipientIsDecidedAlone() {
        var carol = UUID.randomUUID();
        var dave = UUID.randomUUID();
        stored.put(alice, with(choice(MY_REQUESTS, false, IMMEDIATE, false, true)));
        stored.put(bob, with(choice(MY_REQUESTS, true, OFF, true, false)));
        stored.put(carol, quietAtNoon());

        var plan = plan(QUERY_APPROVED, false, alice, bob, carol, dave);

        assertThat(plan.inApp()).containsExactly(bob, carol, dave);
        assertThat(plan.emailNow()).containsExactly(recipient(alice), recipient(dave));
        assertThat(plan.emailHeld())
                .containsExactly(new HeldEmail(recipient(carol), END_OF_QUIET_HOURS));
        assertThat(plan.push()).containsExactly(bob, dave);
        assertThat(plan.slackDm()).containsExactly(alice);
    }

    /** Security alerts, the weekly digest and the channel test. */
    @ParameterizedTest
    @EnumSource(value = NotificationEventType.class, names = {"BREAK_GLASS_EXECUTED",
            "DEPLOYMENT_BREAK_GLASS_EXECUTED", "AI_HIGH_RISK", "ANOMALY_DETECTED",
            "SENSITIVE_RESULT_EXPORTED", "WEEKLY_DIGEST", "TEST"})
    void aMandatoryNotificationReachesAUserWhoMutedEverythingAndIsInQuietHours(
            NotificationEventType eventType) {
        assertReachesTheMutedUser(eventType, false);
    }

    @Test
    void soDoesTheAlertForABreakGlassApiCallButNotAnOrdinaryOne() {
        assertReachesTheMutedUser(API_REQUEST_EXECUTED, true);

        var ordinary = plan(API_REQUEST_EXECUTED, false, alice);
        assertThat(ordinary.inApp()).isEmpty();
        assertThat(ordinary.emailNow()).isEmpty();
        assertThat(ordinary.push()).isEmpty();
    }

    @Test
    void aMandatoryNotificationSendsTheSlackMessageOnlyToWhoAskedForItEvenInQuietHours() {
        stored.put(alice, quietAtNoon(
                choice(NotificationCategory.SECURITY_ALERTS, true, IMMEDIATE, true, true)));
        stored.put(bob, quietAtNoon());

        assertThat(plan(NotificationEventType.BREAK_GLASS_EXECUTED, false, alice, bob).slackDm())
                .containsExactly(alice);
    }

    @Test
    void aRecipientWithoutAnAccountIsMailedButHasNoOtherPath() {
        var external = new RecipientView(null, "external@example.com", "External");

        var plan = planner.plan(context(QUERY_APPROVED, false, List.of(external, recipient(alice))), NOON);

        assertThat(plan.emailNow()).containsExactly(external, recipient(alice));
        assertThat(plan.inApp()).containsExactly(alice);
        assertThat(plan.push()).containsExactly(alice);
    }

    @Test
    void noRecipientsMeansAnEmptyPlan() {
        var empty = new DeliveryPlan(Set.of(), List.of(), List.of(), Set.of(), Set.of());

        assertThat(planner.plan(context(QUERY_APPROVED, false, null), NOON)).isEqualTo(empty);
        assertThat(planner.plan(context(QUERY_APPROVED, false, List.of()), NOON)).isEqualTo(empty);
    }

    @Test
    void theInboxRecipientsAreThoseWhoKeptTheBellForTheCategory() {
        stored.put(alice, with(choice(NotificationCategory.ACCESS_AND_LIMITS, false, IMMEDIATE, true, false)));

        assertThat(planner.inAppRecipients(NotificationEventType.ACCESS_REQUEST_APPROVED, Set.of(alice, bob)))
                .containsExactly(bob);
        assertThat(planner.inAppRecipients(NotificationEventType.ACCESS_REQUEST_SUBMITTED, Set.of(alice, bob)))
                .containsExactlyInAnyOrder(alice, bob);
    }

    @ParameterizedTest
    @EnumSource(value = NotificationEventType.class, names = {"BREAK_GLASS_EXECUTED", "WEEKLY_DIGEST"})
    void theInboxRecipientsOfAMandatoryEventAreNotFiltered(NotificationEventType eventType) {
        stored.put(alice, mutedAndQuiet());

        assertThat(planner.inAppRecipients(eventType, Set.of(alice))).containsExactly(alice);
    }

    private void assertReachesTheMutedUser(NotificationEventType eventType, boolean emergencyAccess) {
        stored.put(alice, mutedAndQuiet());

        var plan = plan(eventType, emergencyAccess, alice);

        assertThat(plan.inApp()).containsExactly(alice);
        assertThat(plan.emailNow()).containsExactly(recipient(alice));
        assertThat(plan.emailHeld()).isEmpty();
        assertThat(plan.push()).containsExactly(alice);
        assertThat(plan.slackDm()).isEmpty();
    }

    private DeliveryPlan plan(NotificationEventType eventType, boolean emergencyAccess, UUID... userIds) {
        var recipients = Arrays.stream(userIds)
                .map(NotificationPreferenceFixtures::recipient)
                .toList();
        return planner.plan(context(eventType, emergencyAccess, recipients), NOON);
    }
}
