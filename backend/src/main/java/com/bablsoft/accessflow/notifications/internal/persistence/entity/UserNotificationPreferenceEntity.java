package com.bablsoft.accessflow.notifications.internal.persistence.entity;

import jakarta.persistence.Access;
import jakarta.persistence.AccessType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.time.LocalTime;
import java.util.UUID;

/**
 * A user's quiet hours, time zone and digest hour (#1482). A user without a row has the defaults.
 * {@code userId} and {@code organizationId} are real FKs in the schema, mapped as bare UUIDs because
 * the module owns no JPA association into {@code core}.
 */
@Entity
@Table(name = "user_notification_preferences")
@Access(AccessType.FIELD)
@Getter
@Setter
@NoArgsConstructor
public class UserNotificationPreferenceEntity {

    @Id
    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    /** IANA zone id; null means UTC. */
    @Column(length = 64)
    private String timezone;

    @Column(name = "quiet_hours_start")
    private LocalTime quietHoursStart;

    @Column(name = "quiet_hours_end")
    private LocalTime quietHoursEnd;

    @Column(name = "digest_hour", nullable = false)
    private short digestHour = 8;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    /**
     * A wrapper on purpose: null is how Spring Data knows that the row is new, since the id is assigned.
     * With a primitive it merges, and a first save that lost the race would overwrite the winner's row
     * instead of failing on the primary key.
     */
    @Version
    @Column(nullable = false)
    private Long version;
}
