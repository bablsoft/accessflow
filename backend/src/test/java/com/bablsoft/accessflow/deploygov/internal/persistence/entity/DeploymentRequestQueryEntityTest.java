package com.bablsoft.accessflow.deploygov.internal.persistence.entity;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DeploymentRequestQueryEntityTest {

    @Test
    void gettersReturnSetValues() {
        var entity = new DeploymentRequestQueryEntity();
        var id = UUID.randomUUID();
        var deploymentRequestId = UUID.randomUUID();
        var queryRequestId = UUID.randomUUID();
        var organizationId = UUID.randomUUID();
        var createdAt = Instant.parse("2026-12-01T10:00:00Z");

        entity.setId(id);
        entity.setDeploymentRequestId(deploymentRequestId);
        entity.setQueryRequestId(queryRequestId);
        entity.setOrganizationId(organizationId);
        entity.setSequenceOrder(3);
        entity.setCreatedAt(createdAt);

        assertThat(entity.getId()).isEqualTo(id);
        assertThat(entity.getDeploymentRequestId()).isEqualTo(deploymentRequestId);
        assertThat(entity.getQueryRequestId()).isEqualTo(queryRequestId);
        assertThat(entity.getOrganizationId()).isEqualTo(organizationId);
        assertThat(entity.getSequenceOrder()).isEqualTo(3);
        assertThat(entity.getCreatedAt()).isEqualTo(createdAt);
    }

    @Test
    void createdAtDefaultsToNow() {
        var before = Instant.now();

        var entity = new DeploymentRequestQueryEntity();

        assertThat(entity.getCreatedAt()).isBetween(before, Instant.now());
        assertThat(entity.getSequenceOrder()).isZero();
    }
}
