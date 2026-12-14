package com.bablsoft.accessflow.deploygov.internal.persistence.entity;

import jakarta.persistence.Access;
import jakarta.persistence.AccessType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * One governed query request a deployment request ships (#1030). Written once at trigger time and
 * never updated. Holds no query status: readers resolve it live.
 */
@Entity
@Table(name = "deployment_request_queries")
@Access(AccessType.FIELD)
@Getter
@Setter
@NoArgsConstructor
public class DeploymentRequestQueryEntity {

    @Id
    private UUID id;

    @Column(name = "deployment_request_id", nullable = false, updatable = false)
    private UUID deploymentRequestId;

    @Column(name = "query_request_id", nullable = false, updatable = false)
    private UUID queryRequestId;

    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;

    @Column(name = "sequence_order", nullable = false, updatable = false)
    private int sequenceOrder;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
