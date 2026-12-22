package com.bablsoft.accessflow.apigov.internal.persistence.entity;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class ApiOperationPaginationEntityTest {

    @Test
    void newEntityCarriesTheColumnDefaults() {
        var before = Instant.now();

        var entity = new ApiOperationPaginationEntity();

        assertThat(entity.getCreatedAt()).isBetween(before, Instant.now());
        assertThat(entity.getConfig()).isNull();
        assertThat(entity.getUpdatedAt()).isBetween(before, Instant.now());
    }
}
