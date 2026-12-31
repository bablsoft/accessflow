package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.api.NotificationCategoryPreferenceView;
import com.bablsoft.accessflow.notifications.api.NotificationPreferenceConcurrentUpdateException;
import com.bablsoft.accessflow.notifications.api.NotificationPreferenceInvalidException;
import com.bablsoft.accessflow.notifications.api.NotificationPreferenceInvalidException.Reason;
import com.bablsoft.accessflow.notifications.api.SlackAppConfigService;
import com.bablsoft.accessflow.notifications.api.SlackAppConfigView;
import com.bablsoft.accessflow.notifications.api.UpdateNotificationPreferencesCommand;
import com.bablsoft.accessflow.notifications.api.UpdateNotificationPreferencesCommand.CategoryPreference;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.UserNotificationCategoryPreferenceEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.UserNotificationPreferenceEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.UserSlackMappingEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.UserNotificationCategoryPreferenceRepository;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.UserNotificationPreferenceRepository;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.UserSlackMappingRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static com.bablsoft.accessflow.notifications.api.NotificationCategory.MY_REQUESTS;
import static com.bablsoft.accessflow.notifications.api.NotificationCategory.REVIEW_REQUESTS;
import static com.bablsoft.accessflow.notifications.api.NotificationCategory.SECURITY_ALERTS;
import static com.bablsoft.accessflow.notifications.api.NotificationEmailMode.DAILY_DIGEST;
import static com.bablsoft.accessflow.notifications.api.NotificationEmailMode.IMMEDIATE;
import static com.bablsoft.accessflow.notifications.api.NotificationEmailMode.OFF;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultNotificationPreferenceServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-31T12:00:00Z");
    private static final LocalTime TEN_PM = LocalTime.of(22, 0);
    private static final LocalTime SEVEN_AM = LocalTime.of(7, 0);

    @Mock UserNotificationPreferenceRepository preferences;
    @Mock UserNotificationCategoryPreferenceRepository categoryPreferences;
    @Mock SlackAppConfigService slackAppConfigService;
    @Mock UserSlackMappingRepository slackMappings;
    @Captor ArgumentCaptor<Iterable<UserNotificationCategoryPreferenceEntity>> savedCategories;

    private final UUID organizationId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private DefaultNotificationPreferenceService service;

    @BeforeEach
    void setUp() {
        service = new DefaultNotificationPreferenceService(preferences, categoryPreferences,
                slackAppConfigService, slackMappings, Clock.fixed(NOW, ZoneOffset.UTC));
        lenient().when(preferences.saveAndFlush(any())).thenAnswer(inv -> {
            UserNotificationPreferenceEntity row = inv.getArgument(0);
            if (row.getVersion() == null) {
                row.setVersion(0L);
            }
            return row;
        });
    }

    @Test
    void aUserWithoutARowGetsTheDefaults() {
        var view = service.get(organizationId, userId);

        assertThat(view.timezone()).isNull();
        assertThat(view.quietHoursStart()).isNull();
        assertThat(view.quietHoursEnd()).isNull();
        assertThat(view.digestHour()).isEqualTo(8);
        assertThat(view.version()).isZero();
        assertThat(view.slackDmAvailable()).isFalse();
        assertThat(view.categories()).extracting(NotificationCategoryPreferenceView::category)
                .containsExactly(NotificationCategory.values());
        assertThat(view.categories()).allSatisfy(category -> {
            assertThat(category.inApp()).isTrue();
            assertThat(category.emailMode()).isEqualTo(IMMEDIATE);
            assertThat(category.push()).isTrue();
            assertThat(category.slackDm()).isFalse();
            assertThat(category.locked()).isEqualTo(category.category() == SECURITY_ALERTS);
            assertThat(category.digestible())
                    .isEqualTo(NotificationCategories.digestible(category.category()));
            assertThat(category.pushSupported()).isEqualTo(category.category() == REVIEW_REQUESTS);
        });
    }

    @Test
    void storedRowsAreMergedOverTheDefaults() {
        var row = row(4);
        row.setTimezone("Europe/Berlin");
        row.setQuietHoursStart(TEN_PM);
        row.setQuietHoursEnd(SEVEN_AM);
        row.setDigestHour((short) 17);
        when(preferences.findById(userId)).thenReturn(Optional.of(row));
        var category = new UserNotificationCategoryPreferenceEntity();
        category.setUserId(userId);
        category.setCategory(MY_REQUESTS);
        category.setInApp(false);
        category.setEmailMode(DAILY_DIGEST);
        category.setPush(false);
        category.setSlackDm(true);
        when(categoryPreferences.findAllByUserIdIn(List.of(userId))).thenReturn(List.of(category));

        var view = service.get(organizationId, userId);

        assertThat(view.timezone()).isEqualTo("Europe/Berlin");
        assertThat(view.quietHoursStart()).isEqualTo(TEN_PM);
        assertThat(view.quietHoursEnd()).isEqualTo(SEVEN_AM);
        assertThat(view.digestHour()).isEqualTo(17);
        assertThat(view.version()).isEqualTo(5);
        assertThat(view.categories()).hasSize(6).filteredOn(c -> c.category() == MY_REQUESTS).singleElement()
                .isEqualTo(new NotificationCategoryPreferenceView(MY_REQUESTS, false, DAILY_DIGEST, false,
                        true, false, true, false));
        assertThat(view.categories()).filteredOn(c -> c.category() != MY_REQUESTS)
                .allMatch(NotificationCategoryPreferenceView::inApp);
    }

    @ParameterizedTest
    @CsvSource({
            "active,   true,  true",
            "active,   false, false",
            "inactive, true,  false",
            "none,     true,  false"})
    void aSlackMessageNeedsAnActiveAppAndALinkedAccount(String app, boolean linked, boolean available) {
        slack(app, linked);

        assertThat(service.get(organizationId, userId).slackDmAvailable()).isEqualTo(available);
        assertThat(service.update(organizationId, userId, new UpdateNotificationPreferencesCommand(
                null, null, null, 8, 0, List.of())).slackDmAvailable()).isEqualTo(available);
    }

    @Test
    void theSlackMessageCanBeSwitchedOnBeforeTheAccountIsLinked() {
        slack("active", false);

        var view = service.update(organizationId, userId, new UpdateNotificationPreferencesCommand(
                null, null, null, 8, 0,
                List.of(new CategoryPreference(MY_REQUESTS, true, IMMEDIATE, true, true))));

        assertThat(view.slackDmAvailable()).isFalse();
        assertThat(savedCategoryRows()).singleElement()
                .satisfies(row -> assertThat(row.isSlackDm()).isTrue());
    }

    private void slack(String app, boolean linked) {
        lenient().when(slackAppConfigService.get(organizationId)).thenReturn(app.equals("none")
                ? Optional.empty()
                : Optional.of(new SlackAppConfigView(UUID.randomUUID(), organizationId, "A1", "C1",
                        app.equals("active"), true, true, NOW, NOW)));
        lenient().when(slackMappings.findByUserId(userId))
                .thenReturn(linked ? Optional.of(new UserSlackMappingEntity()) : Optional.empty());
    }

    /** A save that commits between the two reads must end in a 409, not in old categories that look new. */
    @Test
    void theVersionIsReadBeforeTheCategories() {
        service.get(organizationId, userId);

        var order = inOrder(preferences, categoryPreferences);
        order.verify(preferences).findById(userId);
        order.verify(categoryPreferences).findAllByUserIdIn(List.of(userId));
    }

    @Test
    void quietHoursAreStoredToTheMinute() {
        var view = service.update(organizationId, userId,
                times(null, LocalTime.of(22, 0, 30), LocalTime.of(7, 0, 0, 1)));

        assertThat(view.quietHoursStart()).isEqualTo(TEN_PM);
        assertThat(view.quietHoursEnd()).isEqualTo(SEVEN_AM);
    }

    @Test
    void theFirstSaveCreatesTheRowAndItsVersionIsNotZero() {
        var view = service.update(organizationId, userId, new UpdateNotificationPreferencesCommand(
                "Europe/Berlin", TEN_PM, SEVEN_AM, 17, 0,
                List.of(new CategoryPreference(MY_REQUESTS, false, DAILY_DIGEST, false, true))));

        var saved = ArgumentCaptor.forClass(UserNotificationPreferenceEntity.class);
        verify(preferences).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getUserId()).isEqualTo(userId);
        assertThat(saved.getValue().getOrganizationId()).isEqualTo(organizationId);
        assertThat(saved.getValue().getTimezone()).isEqualTo("Europe/Berlin");
        assertThat(saved.getValue().getQuietHoursStart()).isEqualTo(TEN_PM);
        assertThat(saved.getValue().getQuietHoursEnd()).isEqualTo(SEVEN_AM);
        assertThat(saved.getValue().getDigestHour()).isEqualTo((short) 17);
        assertThat(saved.getValue().getCreatedAt()).isEqualTo(NOW);
        assertThat(saved.getValue().getUpdatedAt()).isEqualTo(NOW);
        assertThat(savedCategoryRows()).singleElement().satisfies(row -> {
            assertThat(row.getUserId()).isEqualTo(userId);
            assertThat(row.getCategory()).isEqualTo(MY_REQUESTS);
            assertThat(row.isInApp()).isFalse();
            assertThat(row.getEmailMode()).isEqualTo(DAILY_DIGEST);
            assertThat(row.isPush()).isFalse();
            assertThat(row.isSlackDm()).isTrue();
        });
        assertThat(view.version()).isEqualTo(1);
        assertThat(view.timezone()).isEqualTo("Europe/Berlin");
        assertThat(view.categories()).hasSize(6);
    }

    @Test
    void aLaterSaveKeepsTheCreationTimeAndReplacesTheCategories() {
        var row = row(2);
        row.setCreatedAt(Instant.EPOCH);
        row.setTimezone("Asia/Yerevan");
        when(preferences.findById(userId)).thenReturn(Optional.of(row));

        var view = service.update(organizationId, userId, command(3, List.of()));

        assertThat(row.getCreatedAt()).isEqualTo(Instant.EPOCH);
        assertThat(row.getUpdatedAt()).isEqualTo(NOW);
        assertThat(row.getTimezone()).as("a full replace").isNull();
        assertThat(view.timezone()).isNull();
        var order = inOrder(preferences, categoryPreferences);
        order.verify(preferences).saveAndFlush(row);
        order.verify(categoryPreferences).deleteAllByUserId(userId);
        order.verify(categoryPreferences).saveAll(any());
    }

    @Test
    void aCategoryEqualToItsDefaultIsNotStored() {
        service.update(organizationId, userId, command(0, Arrays.stream(NotificationCategory.values())
                .map(category -> new CategoryPreference(category, true, IMMEDIATE, true, false)).toList()));

        assertThat(savedCategoryRows()).isEmpty();
    }

    @Test
    void anOmittedCategoryGoesBackToItsDefault() {
        when(preferences.findById(userId)).thenReturn(Optional.of(row(0)));

        var view = service.update(organizationId, userId, command(1, List.of(
                new CategoryPreference(REVIEW_REQUESTS, true, OFF, true, false))));

        verify(categoryPreferences).deleteAllByUserId(userId);
        assertThat(savedCategoryRows()).extracting(UserNotificationCategoryPreferenceEntity::getCategory)
                .containsExactly(REVIEW_REQUESTS);
        assertThat(view.categories()).filteredOn(c -> c.category() == MY_REQUESTS).singleElement()
                .satisfies(c -> assertThat(c.emailMode()).isEqualTo(IMMEDIATE));
        assertThat(view.categories()).filteredOn(c -> c.category() == REVIEW_REQUESTS).singleElement()
                .satisfies(c -> assertThat(c.emailMode()).isEqualTo(OFF));
    }

    @Test
    void securityAlertsMayAddTheSlackMessage() {
        service.update(organizationId, userId, command(0, List.of(
                new CategoryPreference(SECURITY_ALERTS, true, IMMEDIATE, true, true))));

        assertThat(savedCategoryRows()).singleElement().satisfies(row -> {
            assertThat(row.getCategory()).isEqualTo(SECURITY_ALERTS);
            assertThat(row.isSlackDm()).isTrue();
        });
    }

    static Stream<Arguments> refusals() {
        return Stream.of(
                arguments(times("Mars/Olympus", null, null), Reason.UNKNOWN_TIMEZONE),
                arguments(times("not a zone!", null, null), Reason.UNKNOWN_TIMEZONE),
                arguments(times("", null, null), Reason.UNKNOWN_TIMEZONE),
                arguments(times(null, TEN_PM, null), Reason.QUIET_HOURS_INCOMPLETE),
                arguments(times(null, null, SEVEN_AM), Reason.QUIET_HOURS_INCOMPLETE),
                arguments(times(null, TEN_PM, TEN_PM), Reason.QUIET_HOURS_EMPTY),
                arguments(times(null, TEN_PM, TEN_PM.plusSeconds(30)), Reason.QUIET_HOURS_EMPTY),
                arguments(choices(new CategoryPreference(MY_REQUESTS, true, IMMEDIATE, true, false),
                        new CategoryPreference(MY_REQUESTS, true, OFF, true, false)), Reason.DUPLICATE_CATEGORY),
                arguments(choices(new CategoryPreference(SECURITY_ALERTS, false, IMMEDIATE, true, false)),
                        Reason.LOCKED_CATEGORY),
                arguments(choices(new CategoryPreference(SECURITY_ALERTS, true, OFF, true, false)),
                        Reason.LOCKED_CATEGORY),
                arguments(choices(new CategoryPreference(SECURITY_ALERTS, true, DAILY_DIGEST, true, false)),
                        Reason.LOCKED_CATEGORY),
                arguments(choices(new CategoryPreference(SECURITY_ALERTS, true, IMMEDIATE, false, true)),
                        Reason.LOCKED_CATEGORY),
                arguments(choices(new CategoryPreference(REVIEW_REQUESTS, true, DAILY_DIGEST, true, false)),
                        Reason.DIGEST_NOT_ALLOWED),
                arguments(choices(new CategoryPreference(MY_REQUESTS, false, OFF, true, true)),
                        Reason.NO_DELIVERY_PATH));
    }

    @ParameterizedTest
    @MethodSource("refusals")
    void aBrokenRuleIsRefusedBeforeAnythingIsRead(UpdateNotificationPreferencesCommand command, Reason reason) {
        assertThatExceptionOfType(NotificationPreferenceInvalidException.class)
                .isThrownBy(() -> service.update(organizationId, userId, command))
                .satisfies(ex -> assertThat(ex.reason()).isEqualTo(reason));

        verifyNoInteractions(preferences, categoryPreferences);
    }

    @ParameterizedTest
    @EnumSource(value = NotificationCategory.class, names = {"REVIEW_REMINDERS", "MY_REQUESTS",
            "ACCESS_AND_LIMITS", "OPERATIONAL_ALERTS"})
    void theOtherCategoriesCanBeDigestedWithTheBellOff(NotificationCategory category) {
        service.update(organizationId, userId, choices(
                new CategoryPreference(category, false, DAILY_DIGEST, true, false)));

        assertThat(savedCategoryRows()).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, 0, 2, 4})
    void aStaleVersionIsAConcurrentUpdate(long version) {
        when(preferences.findById(userId)).thenReturn(Optional.of(row(2)));

        assertThatThrownBy(() -> service.update(organizationId, userId, command(version, List.of())))
                .isInstanceOf(NotificationPreferenceConcurrentUpdateException.class);

        verify(preferences, never()).saveAndFlush(any());
        verifyNoInteractions(categoryPreferences);
    }

    @Test
    void aVersionOfARowThatIsGoneIsAConcurrentUpdate() {
        assertThatThrownBy(() -> service.update(organizationId, userId, command(1, List.of())))
                .isInstanceOf(NotificationPreferenceConcurrentUpdateException.class);
    }

    @Test
    void losingTheRaceToSaveIsAConcurrentUpdate() {
        doThrow(new ObjectOptimisticLockingFailureException(UserNotificationPreferenceEntity.class, userId))
                .when(preferences).saveAndFlush(any());

        assertThatThrownBy(() -> service.update(organizationId, userId, command(0, List.of())))
                .isInstanceOf(NotificationPreferenceConcurrentUpdateException.class);
        verifyNoInteractions(categoryPreferences);
    }

    @Test
    void losingTheRaceToTheFirstSaveIsAConcurrentUpdate() {
        doThrow(new DataIntegrityViolationException("insert",
                new IllegalStateException("violates \"user_notification_preferences_pkey\"")))
                .when(preferences).saveAndFlush(any());

        assertThatThrownBy(() -> service.update(organizationId, userId, command(0, List.of())))
                .isInstanceOf(NotificationPreferenceConcurrentUpdateException.class);
    }

    @Test
    void anyOtherViolationKeepsItsIdentity() {
        for (var message : new String[] {"violates \"user_notification_preferences_user_id_fkey\"", null}) {
            var violation = new DataIntegrityViolationException("insert", new IllegalStateException(message));
            doThrow(violation).when(preferences).saveAndFlush(any());

            assertThatThrownBy(() -> service.update(organizationId, userId, command(0, List.of())))
                    .isSameAs(violation);
        }
    }

    private List<UserNotificationCategoryPreferenceEntity> savedCategoryRows() {
        verify(categoryPreferences).saveAll(savedCategories.capture());
        return List.copyOf((Collection<UserNotificationCategoryPreferenceEntity>)
                savedCategories.getValue());
    }

    private UserNotificationPreferenceEntity row(long version) {
        var row = new UserNotificationPreferenceEntity();
        row.setUserId(userId);
        row.setOrganizationId(organizationId);
        row.setVersion(version);
        return row;
    }

    private static UpdateNotificationPreferencesCommand times(String timezone, LocalTime start, LocalTime end) {
        return new UpdateNotificationPreferencesCommand(timezone, start, end, 8, 0, List.of());
    }

    private static UpdateNotificationPreferencesCommand choices(CategoryPreference... categories) {
        return command(0, List.of(categories));
    }

    private static UpdateNotificationPreferencesCommand command(long version,
                                                                List<CategoryPreference> categories) {
        return new UpdateNotificationPreferencesCommand(null, null, null, 8, version, categories);
    }
}
