package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.UserNotificationCategoryPreferenceEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.UserNotificationPreferenceEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.UserNotificationCategoryPreferenceRepository;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.UserNotificationPreferenceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.CannotCreateTransactionException;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationPreferenceResolverTest {

    @Mock UserNotificationPreferenceRepository preferences;
    @Mock UserNotificationCategoryPreferenceRepository categoryPreferences;

    private NotificationPreferenceResolver resolver;

    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();
    private final UUID carol = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        resolver = new NotificationPreferenceResolver(preferences, categoryPreferences);
    }

    @Test
    void everyUserGetsTheirOwnSettingsAndAnAbsentOneTheDefaults() {
        when(preferences.findAllByUserIdIn(Set.of(alice, bob, carol)))
                .thenReturn(List.of(preference(alice, 6), preference(bob, 20)));
        when(categoryPreferences.findAllByUserIdIn(Set.of(alice, bob, carol)))
                .thenReturn(List.of(bellOff(alice, NotificationCategory.MY_REQUESTS),
                        bellOff(alice, NotificationCategory.REVIEW_REMINDERS)));

        var resolved = resolver.resolve(List.of(alice, bob, carol, alice));

        assertThat(resolved).containsOnlyKeys(alice, bob, carol);
        assertThat(resolved.get(alice).digestHour()).isEqualTo(6);
        assertThat(resolved.get(alice).category(NotificationCategory.MY_REQUESTS).inApp()).isFalse();
        assertThat(resolved.get(alice).category(NotificationCategory.REVIEW_REMINDERS).inApp()).isFalse();
        assertThat(resolved.get(alice).category(NotificationCategory.REVIEW_REQUESTS).inApp()).isTrue();
        assertThat(resolved.get(bob).digestHour()).isEqualTo(20);
        assertThat(resolved.get(bob).categories())
                .isEqualTo(EffectiveNotificationPreferences.DEFAULT.categories());
        assertThat(resolved.get(carol)).isEqualTo(EffectiveNotificationPreferences.DEFAULT);
    }

    @Test
    void whereNobodyStoredAnythingTheCategoriesAreNotRead() {
        when(preferences.findAllByUserIdIn(any())).thenReturn(List.of());

        assertThat(resolver.resolve(List.of(alice)))
                .containsExactly(Map.entry(alice, EffectiveNotificationPreferences.DEFAULT));
        verifyNoInteractions(categoryPreferences);
    }

    @Test
    void noRecipientsMeansNoLookup() {
        assertThat(resolver.resolve(List.of())).isEmpty();
        verifyNoInteractions(preferences, categoryPreferences);
    }

    @Test
    void aFailedLookupMeansTheDefaultsForEverybody() {
        when(preferences.findAllByUserIdIn(any())).thenReturn(List.of(preference(alice, 6)));
        when(categoryPreferences.findAllByUserIdIn(any())).thenThrow(new QueryTimeoutException("slow"));

        assertThat(resolver.resolve(List.of(alice, bob))).containsOnlyKeys(alice, bob)
                .allSatisfy((id, resolved) ->
                        assertThat(resolved).isEqualTo(EffectiveNotificationPreferences.DEFAULT));
    }

    /** What an exhausted connection pool looks like. It is not a DataAccessException. */
    @Test
    void soDoesALookupThatGetsNoConnection() {
        when(preferences.findAllByUserIdIn(any()))
                .thenThrow(new CannotCreateTransactionException("no connection"));

        assertThat(resolver.resolve(List.of(alice)))
                .containsExactly(Map.entry(alice, EffectiveNotificationPreferences.DEFAULT));
    }

    private static UserNotificationPreferenceEntity preference(UUID userId, int digestHour) {
        var entity = new UserNotificationPreferenceEntity();
        entity.setUserId(userId);
        entity.setDigestHour((short) digestHour);
        return entity;
    }

    private static UserNotificationCategoryPreferenceEntity bellOff(UUID userId,
                                                                    NotificationCategory category) {
        var entity = new UserNotificationCategoryPreferenceEntity();
        entity.setUserId(userId);
        entity.setCategory(category);
        entity.setInApp(false);
        return entity;
    }
}
