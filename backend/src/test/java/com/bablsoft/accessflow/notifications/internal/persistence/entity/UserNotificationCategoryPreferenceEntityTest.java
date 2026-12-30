package com.bablsoft.accessflow.notifications.internal.persistence.entity;

import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.api.NotificationEmailMode;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class UserNotificationCategoryPreferenceEntityTest {

    @Test
    void keysAreEqualByUserAndCategory() {
        var userId = UUID.randomUUID();
        var key = new UserNotificationCategoryPreferenceEntity.Key(userId, NotificationCategory.MY_REQUESTS);

        assertThat(key)
                .isEqualTo(new UserNotificationCategoryPreferenceEntity.Key(userId,
                        NotificationCategory.MY_REQUESTS))
                .hasSameHashCodeAs(new UserNotificationCategoryPreferenceEntity.Key(userId,
                        NotificationCategory.MY_REQUESTS))
                .isNotEqualTo(new UserNotificationCategoryPreferenceEntity.Key(UUID.randomUUID(),
                        NotificationCategory.MY_REQUESTS))
                .isNotEqualTo(new UserNotificationCategoryPreferenceEntity.Key(userId,
                        NotificationCategory.REVIEW_REMINDERS))
                .isNotEqualTo(null)
                .isNotEqualTo("key");
    }

    @Test
    void aNewRowKeepsTodaysDelivery() {
        var entity = new UserNotificationCategoryPreferenceEntity();

        assertThat(entity.isInApp()).isTrue();
        assertThat(entity.getEmailMode()).isEqualTo(NotificationEmailMode.IMMEDIATE);
        assertThat(entity.isPush()).isTrue();
        assertThat(entity.isSlackDm()).isFalse();
    }
}
