package com.bablsoft.accessflow.workflow.internal.persistence.entity;

import com.bablsoft.accessflow.workflow.api.QueryDecisionCause;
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
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/** Why one query was approved, rejected or sent to review (#1449), already redacted. */
@Entity
@Table(name = "query_decision_explanations")
@Access(AccessType.FIELD)
@Getter
@Setter
@NoArgsConstructor
public class QueryDecisionExplanationEntity {

    @Id
    private UUID id;

    @Column(name = "query_request_id", nullable = false, updatable = false)
    private UUID queryRequestId;

    @Enumerated(EnumType.STRING)
    @Column(name = "cause", nullable = false, updatable = false, length = 64)
    private QueryDecisionCause cause;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "factors", nullable = false, updatable = false, columnDefinition = "text[]")
    private String[] factors = new String[0];

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
