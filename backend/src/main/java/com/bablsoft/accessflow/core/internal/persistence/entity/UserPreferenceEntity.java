package com.bablsoft.accessflow.core.internal.persistence.entity;

import jakarta.persistence.Access;
import jakarta.persistence.AccessType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/**
 * A user's document of UI preferences (#1503). There is no {@code @Version}: every write holds the
 * row lock, and the last write wins for each key.
 */
@Entity
@Table(name = "user_preferences")
@Access(AccessType.FIELD)
@Getter
@Setter
@NoArgsConstructor
public class UserPreferenceEntity {

    @Id
    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "document", nullable = false, columnDefinition = "jsonb")
    private String document = "{}";

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
