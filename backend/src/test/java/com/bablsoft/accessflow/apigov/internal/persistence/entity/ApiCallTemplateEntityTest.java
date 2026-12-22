package com.bablsoft.accessflow.apigov.internal.persistence.entity;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class ApiCallTemplateEntityTest {

    @Test
    void newEntityCarriesTheColumnDefaults() {
        var before = Instant.now();

        var entity = new ApiCallTemplateEntity();

        assertThat(entity.getCreatedAt()).isBetween(before, Instant.now());
        assertThat(entity.getTags()).isEmpty();
        assertThat(entity.getRequestHeaders()).isEqualTo("{}");
        assertThat(entity.getQueryParams()).isEqualTo("{}");
        assertThat(entity.getFormFields()).isEqualTo("[]");
        assertThat(entity.getBodyType()).isEqualTo(ApiBodyType.RAW);
        assertThat(entity.getVersion()).isZero();
        assertThat(entity.getVisibility()).isNull();
        assertThat(entity.getUpdatedAt()).isBetween(before, Instant.now());
    }
}
