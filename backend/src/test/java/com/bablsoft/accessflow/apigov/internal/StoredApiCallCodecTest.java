package com.bablsoft.accessflow.apigov.internal;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.bablsoft.accessflow.apigov.api.ApiFormField;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class StoredApiCallCodecTest {

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Logger logger = (Logger) LoggerFactory.getLogger(StoredApiCallCodec.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    @BeforeEach
    void captureLogs() {
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void releaseLogs() {
        logger.detachAppender(logs);
    }

    @Test
    void readsEachColumn() {
        var request = new ApiRequestEntity();
        request.setRequestHeaders("{\"h\":\"1\"}");
        request.setQueryParams("{\"q\":\"2\"}");
        request.setVariableOverrides("{\"v\":\"3\"}");
        request.setFormFields("[{\"key\":\"k\",\"type\":\"TEXT\",\"value\":\"4\"}]");

        assertThat(StoredApiCallCodec.requestHeaders(mapper, request)).containsEntry("h", "1").hasSize(1);
        assertThat(StoredApiCallCodec.queryParams(mapper, request)).containsEntry("q", "2").hasSize(1);
        assertThat(StoredApiCallCodec.variableOverrides(mapper, request)).containsEntry("v", "3").hasSize(1);
        assertThat(StoredApiCallCodec.formFields(mapper, request)).containsExactly(
                new ApiFormField("k", ApiFormField.ApiFormFieldType.TEXT, "4", null, null));
        assertThat(logs.list).isEmpty();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    void aBlankColumnReadsAsEmpty(String json) {
        var request = new ApiRequestEntity();
        request.setRequestHeaders(json);
        request.setFormFields(json);

        assertThat(StoredApiCallCodec.requestHeaders(mapper, request)).isEmpty();
        assertThat(StoredApiCallCodec.formFields(mapper, request)).isEmpty();
        assertThat(logs.list).isEmpty();
    }

    @Test
    void anUnreadableColumnReadsAsEmptyAndIsLoggedWithoutItsValue() {
        var request = new ApiRequestEntity();
        request.setId(UUID.randomUUID());
        request.setRequestHeaders("{\"Authorization\": typed-secret");

        assertThat(StoredApiCallCodec.requestHeaders(mapper, request)).isEmpty();

        assertThat(logs.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage()).contains("request_headers", request.getId().toString())
                    .doesNotContain("typed-secret").doesNotContain("Authorization");
            assertThat(event.getThrowableProxy()).isNull();
        });
    }
}
