package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.api.NotificationCategoryPreferenceView;
import com.bablsoft.accessflow.notifications.api.NotificationEmailMode;
import com.bablsoft.accessflow.notifications.api.NotificationPreferenceConcurrentUpdateException;
import com.bablsoft.accessflow.notifications.api.NotificationPreferenceInvalidException;
import com.bablsoft.accessflow.notifications.api.NotificationPreferenceInvalidException.Reason;
import com.bablsoft.accessflow.notifications.api.NotificationPreferenceService;
import com.bablsoft.accessflow.notifications.api.NotificationPreferenceView;
import com.bablsoft.accessflow.notifications.api.SlackAppConfigService;
import com.bablsoft.accessflow.notifications.api.SlackAppConfigView;
import com.bablsoft.accessflow.notifications.api.UpdateNotificationPreferencesCommand;
import com.bablsoft.accessflow.notifications.api.UpdateNotificationPreferencesCommand.CategoryPreference;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.UserNotificationCategoryPreferenceEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.UserNotificationPreferenceEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.UserNotificationCategoryPreferenceRepository;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.UserNotificationPreferenceRepository;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.UserSlackMappingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
class DefaultNotificationPreferenceService implements NotificationPreferenceService {

    static final String PRIMARY_KEY_CONSTRAINT = "user_notification_preferences_pkey";

    private final UserNotificationPreferenceRepository preferences;
    private final UserNotificationCategoryPreferenceRepository categoryPreferences;
    private final SlackAppConfigService slackAppConfigService;
    private final UserSlackMappingRepository slackMappings;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public NotificationPreferenceView get(UUID organizationId, UUID userId) {
        // The version first. If a save commits between the two reads, the caller gets an old version with
        // new categories and a 409 on the next save. The other way round, that save would be lost.
        var preference = preferences.findById(userId);
        var choices = new EnumMap<NotificationCategory, CategoryPreference>(NotificationCategory.class);
        categoryPreferences.findAllByUserIdIn(List.of(userId))
                .forEach(row -> choices.put(row.getCategory(), toChoice(row)));
        var slackDmAvailable = slackDmAvailable(organizationId, userId);
        return preference
                .map(row -> toView(row, version(row), slackDmAvailable, choices))
                .orElseGet(() -> toView(new UserNotificationPreferenceEntity(), 0, slackDmAvailable, choices));
    }

    @Override
    @Transactional
    public NotificationPreferenceView update(UUID organizationId, UUID userId,
                                             UpdateNotificationPreferencesCommand command) {
        var quietHoursStart = toMinute(command.quietHoursStart());
        var quietHoursEnd = toMinute(command.quietHoursEnd());
        validateTimezone(command.timezone());
        validateQuietHours(quietHoursStart, quietHoursEnd);
        var choices = validateCategories(command.categories());
        var existing = preferences.findById(userId);
        if (existing.map(DefaultNotificationPreferenceService::version).orElse(0L) != command.version()) {
            throw new NotificationPreferenceConcurrentUpdateException();
        }
        var now = clock.instant();
        var entity = existing.orElseGet(() -> {
            var created = new UserNotificationPreferenceEntity();
            created.setUserId(userId);
            created.setOrganizationId(organizationId);
            created.setCreatedAt(now);
            return created;
        });
        entity.setTimezone(command.timezone());
        entity.setQuietHoursStart(quietHoursStart);
        entity.setQuietHoursEnd(quietHoursEnd);
        entity.setDigestHour((short) command.digestHour());
        // Also what makes a change to the categories alone move the version.
        entity.setUpdatedAt(now);
        // First, and flushed: the row lock makes a concurrent save wait before it touches the categories.
        var saved = save(entity);
        categoryPreferences.deleteAllByUserId(userId);
        categoryPreferences.saveAll(choices.values().stream()
                .filter(choice -> !choice.equals(NotificationCategories.defaults(choice.category())))
                .map(choice -> toEntity(userId, choice))
                .toList());
        return toView(saved, version(saved), slackDmAvailable(organizationId, userId), choices);
    }

    /** Reads the app's view, not its secrets: a bot token that no longer decrypts must not fail the page. */
    private boolean slackDmAvailable(UUID organizationId, UUID userId) {
        return slackAppConfigService.get(organizationId).filter(SlackAppConfigView::active).isPresent()
                && slackMappings.findByUserId(userId).isPresent();
    }

    private UserNotificationPreferenceEntity save(UserNotificationPreferenceEntity entity) {
        try {
            return preferences.saveAndFlush(entity);
        } catch (OptimisticLockingFailureException ex) {
            throw new NotificationPreferenceConcurrentUpdateException();
        } catch (DataIntegrityViolationException ex) {
            // Only two first saves of one user are a concurrent update; any other violation keeps its
            // own identity.
            var cause = ex.getMostSpecificCause().getMessage();
            if (cause != null && cause.contains(PRIMARY_KEY_CONSTRAINT)) {
                throw new NotificationPreferenceConcurrentUpdateException();
            }
            throw ex;
        }
    }

    /** The API shows minutes, so a finer time would be stored but never seen. */
    private static LocalTime toMinute(LocalTime time) {
        return time == null ? null : time.truncatedTo(ChronoUnit.MINUTES);
    }

    private static void validateTimezone(String timezone) {
        if (timezone == null) {
            return;
        }
        try {
            ZoneId.of(timezone);
        } catch (DateTimeException ex) {
            throw new NotificationPreferenceInvalidException(Reason.UNKNOWN_TIMEZONE);
        }
    }

    private static void validateQuietHours(LocalTime start, LocalTime end) {
        if ((start == null) != (end == null)) {
            throw new NotificationPreferenceInvalidException(Reason.QUIET_HOURS_INCOMPLETE);
        }
        if (start != null && start.equals(end)) {
            throw new NotificationPreferenceInvalidException(Reason.QUIET_HOURS_EMPTY);
        }
    }

    private static Map<NotificationCategory, CategoryPreference> validateCategories(
            List<CategoryPreference> requested) {
        var choices = new EnumMap<NotificationCategory, CategoryPreference>(NotificationCategory.class);
        for (var choice : requested) {
            var category = choice.category();
            if (choices.put(category, choice) != null) {
                throw new NotificationPreferenceInvalidException(Reason.DUPLICATE_CATEGORY);
            }
            if (NotificationCategories.locked(category) && mutes(choice)) {
                throw new NotificationPreferenceInvalidException(Reason.LOCKED_CATEGORY);
            }
            if (choice.emailMode() == NotificationEmailMode.DAILY_DIGEST
                    && !NotificationCategories.digestible(category)) {
                throw new NotificationPreferenceInvalidException(Reason.DIGEST_NOT_ALLOWED);
            }
            if (!choice.inApp() && choice.emailMode() == NotificationEmailMode.OFF) {
                throw new NotificationPreferenceInvalidException(Reason.NO_DELIVERY_PATH);
            }
        }
        return choices;
    }

    /** The Slack direct message is left out: it adds a path, and adding one never mutes anything. */
    private static boolean mutes(CategoryPreference choice) {
        var defaults = NotificationCategories.defaults(choice.category());
        return choice.inApp() != defaults.inApp()
                || choice.emailMode() != defaults.emailMode()
                || choice.push() != defaults.push();
    }

    /**
     * One more than the stored version. A row starts at 0, which would look the same as no row, and a
     * client that saw no row could overwrite a first save it never read.
     */
    private static long version(UserNotificationPreferenceEntity row) {
        return row.getVersion() + 1;
    }

    static CategoryPreference toChoice(UserNotificationCategoryPreferenceEntity row) {
        return new CategoryPreference(row.getCategory(), row.isInApp(), row.getEmailMode(), row.isPush(),
                row.isSlackDm());
    }

    private static UserNotificationCategoryPreferenceEntity toEntity(UUID userId, CategoryPreference choice) {
        var entity = new UserNotificationCategoryPreferenceEntity();
        entity.setUserId(userId);
        entity.setCategory(choice.category());
        entity.setInApp(choice.inApp());
        entity.setEmailMode(choice.emailMode());
        entity.setPush(choice.push());
        entity.setSlackDm(choice.slackDm());
        return entity;
    }

    private static NotificationPreferenceView toView(UserNotificationPreferenceEntity row, long version,
                                                     boolean slackDmAvailable,
                                                     Map<NotificationCategory, CategoryPreference> choices) {
        var categories = Arrays.stream(NotificationCategory.values())
                .map(category -> toView(choices.getOrDefault(category, NotificationCategories.defaults(category))))
                .toList();
        return new NotificationPreferenceView(row.getTimezone(), row.getQuietHoursStart(),
                row.getQuietHoursEnd(), row.getDigestHour(), version, slackDmAvailable, categories);
    }

    private static NotificationCategoryPreferenceView toView(CategoryPreference choice) {
        var category = choice.category();
        return new NotificationCategoryPreferenceView(category, choice.inApp(), choice.emailMode(),
                choice.push(), choice.slackDm(), NotificationCategories.locked(category),
                NotificationCategories.digestible(category), NotificationCategories.pushSupported(category));
    }
}
