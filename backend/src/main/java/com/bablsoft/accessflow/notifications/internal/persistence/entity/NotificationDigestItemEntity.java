package com.bablsoft.accessflow.notifications.internal.persistence.entity;

import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import jakarta.persistence.Access;
import jakarta.persistence.AccessType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcType;
import org.hibernate.dialect.type.PostgreSQLEnumJdbcType;

import java.time.Instant;
import java.util.UUID;

/** An email held for one user until {@code deliverAfter} (#1482). */
@Entity
@Table(name = "notification_digest_items")
@Access(AccessType.FIELD)
@Getter
@Setter
@NoArgsConstructor
public class NotificationDigestItemEntity {

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, length = 64)
    private NotificationEventType eventType;

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(nullable = false, columnDefinition = "notification_category")
    private NotificationCategory category;

    @Column(nullable = false, columnDefinition = "text")
    private String subject;

    @Column(name = "link_url", columnDefinition = "text")
    private String linkUrl;

    @Column(name = "deliver_after", nullable = false)
    private Instant deliverAfter;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
