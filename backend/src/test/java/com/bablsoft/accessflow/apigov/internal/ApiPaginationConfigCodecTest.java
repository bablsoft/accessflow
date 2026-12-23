package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiPaginationConfig;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStrategy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class ApiPaginationConfigCodecTest {

    private final ApiPaginationConfigCodec codec = new ApiPaginationConfigCodec(JsonMapper.builder().build());

    @Test
    void roundTrips() {
        var config = new ApiPaginationConfig(ApiPaginationStrategy.OFFSET, null, null, "offset", "limit", 50,
                "data.rows", 4);

        assertThat(codec.read(codec.write(config), "connector 1")).contains(config);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "{}", "null", "not json", "{\"strategy\":\"TELEPATHY\"}", "[1]"})
    void anUnusableValueCountsAsNoConfig(String stored) {
        assertThat(codec.read(stored, "connector 1")).isEmpty();
    }
}
