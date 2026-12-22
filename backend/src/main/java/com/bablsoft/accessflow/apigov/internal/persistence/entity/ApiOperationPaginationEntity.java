package com.bablsoft.accessflow.apigov.internal.persistence.entity;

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
 * One operation's pagination config (#977). {@code config} is a serialized
 * {@code ApiPaginationConfig}; the owning service maps it.
 */
@Entity
@Table(name = "api_operation_pagination")
@Access(AccessType.FIELD)
@Getter
@Setter
@NoArgsConstructor
public class ApiOperationPaginationEntity {

    @Id
    private UUID id;

    @Column(name = "connector_id", nullable = false)
    private UUID connectorId;

    @Column(name = "operation_id", nullable = false, columnDefinition = "text")
    private String operationId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private String config;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();
}
