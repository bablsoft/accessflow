package com.bablsoft.accessflow.notifications.internal.persistence.entity;

import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.api.NotificationEmailMode;
import jakarta.persistence.Access;
import jakarta.persistence.AccessType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcType;
import org.hibernate.dialect.type.PostgreSQLEnumJdbcType;

import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

/**
 * One user's delivery choices for one category (#1482). Composite key {@code (user_id, category)}; the
 * user must have a {@link UserNotificationPreferenceEntity} row.
 */
@Entity
@Table(name = "user_notification_category_preferences")
@IdClass(UserNotificationCategoryPreferenceEntity.Key.class)
@Access(AccessType.FIELD)
@Getter
@Setter
@NoArgsConstructor
public class UserNotificationCategoryPreferenceEntity {

    @Id
    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Id
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(nullable = false, columnDefinition = "notification_category")
    private NotificationCategory category;

    @Column(name = "in_app", nullable = false)
    private boolean inApp = true;

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(name = "email_mode", nullable = false, columnDefinition = "notification_email_mode")
    private NotificationEmailMode emailMode = NotificationEmailMode.IMMEDIATE;

    @Column(nullable = false)
    private boolean push = true;

    @Column(name = "slack_dm", nullable = false)
    private boolean slackDm = false;

    public static class Key implements Serializable {

        private UUID userId;
        private NotificationCategory category;

        public Key() {
        }

        public Key(UUID userId, NotificationCategory category) {
            this.userId = userId;
            this.category = category;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key other
                    && Objects.equals(userId, other.userId)
                    && category == other.category;
        }

        @Override
        public int hashCode() {
            return Objects.hash(userId, category);
        }
    }
}
