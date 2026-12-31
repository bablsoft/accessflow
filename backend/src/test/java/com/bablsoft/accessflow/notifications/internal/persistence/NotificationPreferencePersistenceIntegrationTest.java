package com.bablsoft.accessflow.notifications.internal.persistence;

import com.bablsoft.accessflow.EscalationFixtures;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.api.NotificationEmailMode;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.NotificationDigestItemEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.UserNotificationCategoryPreferenceEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.UserNotificationPreferenceEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.UserSlackMappingEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.NotificationDigestItemRepository;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.UserNotificationCategoryPreferenceRepository;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.UserNotificationPreferenceRepository;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.UserSlackMappingRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.data.domain.Limit;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The notification preference tables (#1482) against real PostgreSQL. */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class NotificationPreferencePersistenceIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-31T12:00:00.123456Z");

    @Autowired UserNotificationPreferenceRepository preferences;
    @Autowired UserNotificationCategoryPreferenceRepository categoryPreferences;
    @Autowired NotificationDigestItemRepository digestItems;
    @Autowired UserSlackMappingRepository slackMappings;
    @Autowired JdbcTemplate jdbc;
    // The only TransactionTemplate bean belongs to the audit data source.
    @Autowired PlatformTransactionManager transactionManager;

    private UUID organization;
    private UUID alice;
    private UUID bob;

    @BeforeEach
    void setUp() {
        EscalationFixtures.cleanup(jdbc);
        organization = EscalationFixtures.organization(jdbc);
        alice = EscalationFixtures.user(jdbc, organization);
        bob = EscalationFixtures.user(jdbc, organization);
    }

    @AfterEach
    void tearDown() {
        EscalationFixtures.cleanup(jdbc);
    }

    @Test
    void roundTripsAPreferenceRow() {
        var entity = preference(alice);
        entity.setTimezone("Europe/Berlin");
        entity.setQuietHoursStart(LocalTime.of(22, 0));
        entity.setQuietHoursEnd(LocalTime.of(7, 30));
        entity.setDigestHour((short) 17);
        entity.setCreatedAt(NOW);
        entity.setUpdatedAt(NOW);
        preferences.saveAndFlush(entity);

        var stored = preferences.findById(alice).orElseThrow();
        assertThat(stored.getOrganizationId()).isEqualTo(organization);
        assertThat(stored.getTimezone()).isEqualTo("Europe/Berlin");
        assertThat(stored.getQuietHoursStart()).isEqualTo(LocalTime.of(22, 0));
        assertThat(stored.getQuietHoursEnd()).isEqualTo(LocalTime.of(7, 30));
        assertThat(stored.getDigestHour()).isEqualTo((short) 17);
        assertThat(stored.getCreatedAt()).isEqualTo(NOW);
        assertThat(stored.getUpdatedAt()).isEqualTo(NOW);
    }

    @Test
    void aStalePreferenceWriteIsRefused() {
        preferences.saveAndFlush(preference(alice));
        var first = preferences.findById(alice).orElseThrow();
        var second = preferences.findById(alice).orElseThrow();
        first.setDigestHour((short) 6);
        preferences.saveAndFlush(first);

        second.setDigestHour((short) 9);

        assertThatThrownBy(() -> preferences.saveAndFlush(second))
                .isInstanceOf(ObjectOptimisticLockingFailureException.class);
    }

    /** What decides the race between two first saves (#1483): the second must insert, not update. */
    @Test
    void aSecondFirstSaveFailsOnThePrimaryKey() {
        var winner = preference(alice);
        winner.setTimezone("Europe/Berlin");
        preferences.saveAndFlush(winner);

        assertThatThrownBy(() -> preferences.saveAndFlush(preference(alice)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("user_notification_preferences_pkey");

        assertThat(preferences.findById(alice).orElseThrow().getTimezone()).isEqualTo("Europe/Berlin");
    }

    @ParameterizedTest
    @ValueSource(strings = {"REVIEW_REQUESTS", "REVIEW_REMINDERS", "MY_REQUESTS", "ACCESS_AND_LIMITS",
            "OPERATIONAL_ALERTS", "SECURITY_ALERTS"})
    void roundTripsACategoryRow(NotificationCategory category) {
        preferences.saveAndFlush(preference(alice));
        for (var mode : NotificationEmailMode.values()) {
            var entity = categoryPreference(alice, category);
            entity.setEmailMode(mode);
            entity.setPush(false);
            entity.setSlackDm(true);
            categoryPreferences.saveAndFlush(entity);

            var stored = categoryPreferences.findById(
                    new UserNotificationCategoryPreferenceEntity.Key(alice, category)).orElseThrow();
            assertThat(stored.getCategory()).isEqualTo(category);
            assertThat(stored.isInApp()).isTrue();
            assertThat(stored.getEmailMode()).isEqualTo(mode);
            assertThat(stored.isPush()).isFalse();
            assertThat(stored.isSlackDm()).isTrue();
        }
    }

    @Test
    void roundTripsADigestItem() {
        var item = digestItem(alice);
        digestItems.saveAndFlush(item);

        var stored = digestItems.findById(item.getId()).orElseThrow();
        assertThat(stored.getUserId()).isEqualTo(alice);
        assertThat(stored.getOrganizationId()).isEqualTo(organization);
        assertThat(stored.getEventType()).isEqualTo(NotificationEventType.QUERY_APPROVED);
        assertThat(stored.getCategory()).isEqualTo(NotificationCategory.MY_REQUESTS);
        assertThat(stored.getSubject()).isEqualTo("Query approved");
        assertThat(stored.getLinkUrl()).isEqualTo("https://app.example.test/queries/1");
        assertThat(stored.getDeliverAfter()).isEqualTo(NOW);
        assertThat(stored.getCreatedAt()).isEqualTo(NOW);
    }

    @Test
    void theColumnDefaultsAreTodaysDelivery() {
        jdbc.update("INSERT INTO user_notification_preferences (user_id, organization_id) VALUES (?, ?)",
                alice, organization);
        jdbc.update("INSERT INTO user_notification_category_preferences (user_id, category) "
                + "VALUES (?, 'MY_REQUESTS')", alice);

        var preference = preferences.findById(alice).orElseThrow();
        assertThat(preference.getTimezone()).isNull();
        assertThat(preference.getQuietHoursStart()).isNull();
        assertThat(preference.getQuietHoursEnd()).isNull();
        assertThat(preference.getDigestHour()).isEqualTo((short) 8);
        assertThat(preference.getVersion()).isZero();
        var category = categoryPreferences.findAllByUserIdIn(List.of(alice)).getFirst();
        assertThat(category).usingRecursiveComparison()
                .isEqualTo(categoryPreference(alice, NotificationCategory.MY_REQUESTS));
    }

    @Test
    void quietHoursNeedBothEnds() {
        var onlyStart = preference(alice);
        onlyStart.setQuietHoursStart(LocalTime.of(22, 0));
        var onlyEnd = preference(bob);
        onlyEnd.setQuietHoursEnd(LocalTime.of(7, 0));

        for (var entity : List.of(onlyStart, onlyEnd)) {
            assertThatThrownBy(() -> preferences.saveAndFlush(entity))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("chk_user_notification_preferences_quiet_hours");
        }
    }

    @ParameterizedTest
    @ValueSource(shorts = {-1, 24})
    void theDigestHourIsAnHourOfTheDay(short hour) {
        var entity = preference(alice);
        entity.setDigestHour(hour);

        assertThatThrownBy(() -> preferences.saveAndFlush(entity))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("chk_user_notification_preferences_digest_hour");
    }

    @Test
    void theBellAndEmailCannotBothBeOff() {
        preferences.saveAndFlush(preference(alice));
        var entity = categoryPreference(alice, NotificationCategory.MY_REQUESTS);
        entity.setInApp(false);
        entity.setEmailMode(NotificationEmailMode.DAILY_DIGEST);
        categoryPreferences.saveAndFlush(entity);

        entity.setEmailMode(NotificationEmailMode.OFF);

        assertThatThrownBy(() -> categoryPreferences.saveAndFlush(entity))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("chk_user_notification_category_preferences_reachable");
    }

    @Test
    void readsTheRowsOfSeveralUsersAtOnce() {
        var carol = EscalationFixtures.user(jdbc, organization);
        for (var user : List.of(alice, bob, carol)) {
            preferences.saveAndFlush(preference(user));
            categoryPreferences.saveAndFlush(categoryPreference(user, NotificationCategory.MY_REQUESTS));
        }

        assertThat(preferences.findAllByUserIdIn(List.of(alice, bob, UUID.randomUUID())))
                .extracting(UserNotificationPreferenceEntity::getUserId)
                .containsExactlyInAnyOrder(alice, bob);
        assertThat(categoryPreferences.findAllByUserIdIn(List.of(alice, bob, UUID.randomUUID())))
                .extracting(UserNotificationCategoryPreferenceEntity::getUserId)
                .containsExactlyInAnyOrder(alice, bob);
    }

    @Test
    void readsTheSlackAccountsOfSeveralUsersAtOnce() {
        var carol = EscalationFixtures.user(jdbc, organization);
        slackMappings.saveAllAndFlush(List.of(slackMapping(alice, "U-alice"), slackMapping(carol, "U-carol")));

        assertThat(slackMappings.findAllByUserIdIn(List.of(alice, bob)))
                .extracting(UserSlackMappingEntity::getSlackUserId).containsExactly("U-alice");
    }

    @Test
    void aUsersCategoryRowsCanBeReplacedInOneTransaction() {
        preferences.saveAndFlush(preference(alice));
        preferences.saveAndFlush(preference(bob));
        categoryPreferences.saveAndFlush(categoryPreference(alice, NotificationCategory.MY_REQUESTS));
        categoryPreferences.saveAndFlush(categoryPreference(alice, NotificationCategory.REVIEW_REMINDERS));
        categoryPreferences.saveAndFlush(categoryPreference(bob, NotificationCategory.MY_REQUESTS));

        var replacement = categoryPreference(alice, NotificationCategory.MY_REQUESTS);
        replacement.setPush(false);
        var deleted = new TransactionTemplate(transactionManager).execute(status -> {
            // Read first, as a caller that validates the change does: the rows are now managed.
            preferences.findById(alice).orElseThrow().setDigestHour((short) 17);
            assertThat(categoryPreferences.findAllByUserIdIn(List.of(alice))).hasSize(2);
            var count = categoryPreferences.deleteAllByUserId(alice);
            categoryPreferences.save(replacement);
            return count;
        });

        assertThat(deleted).isEqualTo(2);
        assertThat(preferences.findById(alice).orElseThrow().getDigestHour())
                .as("a pending change to another entity survives").isEqualTo((short) 17);
        assertThat(categoryPreferences.findAllByUserIdIn(List.of(alice))).singleElement()
                .satisfies(row -> assertThat(row.isPush()).isFalse());
        assertThat(categoryPreferences.findAllByUserIdIn(List.of(bob))).hasSize(1);
    }

    @Test
    void deletingTheUserDeletesTheirRows() {
        for (var user : List.of(alice, bob)) {
            preferences.saveAndFlush(preference(user));
            categoryPreferences.saveAndFlush(categoryPreference(user, NotificationCategory.MY_REQUESTS));
        }
        var gone = digestItems.saveAndFlush(digestItem(alice)).getId();
        var kept = digestItems.saveAndFlush(digestItem(bob)).getId();

        jdbc.update("DELETE FROM users WHERE id = ?", alice);

        assertThat(preferences.findAllByUserIdIn(List.of(alice, bob)))
                .extracting(UserNotificationPreferenceEntity::getUserId).containsExactly(bob);
        assertThat(categoryPreferences.findAllByUserIdIn(List.of(alice, bob)))
                .extracting(UserNotificationCategoryPreferenceEntity::getUserId).containsExactly(bob);
        assertThat(digestItems.findById(gone)).isEmpty();
        assertThat(digestItems.findById(kept)).isPresent();
    }

    @Test
    void findsTheUsersWithDueItemsPageByPage() {
        var carol = EscalationFixtures.user(jdbc, organization);
        for (var user : List.of(alice, bob, carol)) {
            digestItems.saveAndFlush(digestItem(user));
            digestItems.saveAndFlush(digestItem(user));
        }
        var dave = EscalationFixtures.user(jdbc, organization);
        digestItems.saveAndFlush(digestItem(dave, NOW.plusSeconds(1)));

        var first = digestItems.findDueUserIds(NOW, new UUID(0L, 0L), Limit.of(2));
        var second = digestItems.findDueUserIds(NOW, first.getLast(), Limit.of(2));

        assertThat(first).hasSize(2);
        assertThat(second).hasSize(1);
        assertThat(Stream.concat(first.stream(), second.stream()))
                .containsExactlyInAnyOrder(alice, bob, carol);
        assertThat(digestItems.findDueUserIds(NOW, second.getLast(), Limit.of(2))).isEmpty();
    }

    @Test
    void readsOneUsersDueItemsOldestFirst() {
        var later = digestItem(alice);
        later.setCreatedAt(NOW.plusSeconds(5));
        var earlier = digestItem(alice);
        digestItems.saveAllAndFlush(List.of(later, earlier, digestItem(alice, NOW.plusSeconds(1)),
                digestItem(bob)));

        var due = new TransactionTemplate(transactionManager)
                .execute(status -> digestItems.findDueForUpdate(alice, NOW));

        assertThat(due).extracting(NotificationDigestItemEntity::getId)
                .containsExactly(earlier.getId(), later.getId());
    }

    @Test
    void deletesOnlyItemsThatWereDueBeforeTheCutoff() {
        var old = digestItem(alice, NOW.minusSeconds(1));
        var atTheCutoff = digestItem(alice, NOW);
        digestItems.saveAllAndFlush(List.of(old, atTheCutoff));

        assertThat(digestItems.deleteAllDueBefore(NOW)).isEqualTo(1);

        assertThat(digestItems.findById(old.getId())).isEmpty();
        assertThat(digestItems.findById(atTheCutoff.getId())).isPresent();
    }

    private UserSlackMappingEntity slackMapping(UUID userId, String slackUserId) {
        var entity = new UserSlackMappingEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(organization);
        entity.setUserId(userId);
        entity.setSlackUserId(slackUserId);
        return entity;
    }

    private NotificationDigestItemEntity digestItem(UUID userId, Instant deliverAfter) {
        var item = digestItem(userId);
        item.setDeliverAfter(deliverAfter);
        return item;
    }

    private UserNotificationPreferenceEntity preference(UUID userId) {
        var entity = new UserNotificationPreferenceEntity();
        entity.setUserId(userId);
        entity.setOrganizationId(organization);
        return entity;
    }

    private static UserNotificationCategoryPreferenceEntity categoryPreference(UUID userId,
                                                                              NotificationCategory category) {
        var entity = new UserNotificationCategoryPreferenceEntity();
        entity.setUserId(userId);
        entity.setCategory(category);
        return entity;
    }

    private NotificationDigestItemEntity digestItem(UUID userId) {
        var item = new NotificationDigestItemEntity();
        item.setId(UUID.randomUUID());
        item.setUserId(userId);
        item.setOrganizationId(organization);
        item.setEventType(NotificationEventType.QUERY_APPROVED);
        item.setCategory(NotificationCategory.MY_REQUESTS);
        item.setSubject("Query approved");
        item.setLinkUrl("https://app.example.test/queries/1");
        item.setDeliverAfter(NOW);
        item.setCreatedAt(NOW);
        return item;
    }
}
