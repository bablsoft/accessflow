package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiPaginationConfig;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStrategy;
import com.bablsoft.accessflow.apigov.api.InvalidApiPaginationConfigException;
import com.bablsoft.accessflow.apigov.internal.config.ApigovRequestProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.support.ResourceBundleMessageSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ApiPaginationConfigValidatorTest {

    private final ApiPaginationConfigValidator validator = new ApiPaginationConfigValidator(
            new ApigovRequestProperties(1L, 1L, 1L, 1, 1, 1, null, null, 20, null), messages());

    private static ResourceBundleMessageSource messages() {
        var source = new ResourceBundleMessageSource();
        source.setBasename("i18n/messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        return source;
    }

    private static ApiPaginationConfig config(ApiPaginationStrategy strategy, String cursorPath,
                                              String cursorParam, String offsetParam, String limitParam,
                                              Integer pageSize, String itemsPath, Integer maxPages) {
        return new ApiPaginationConfig(strategy, cursorPath, cursorParam, offsetParam, limitParam, pageSize,
                itemsPath, maxPages);
    }

    private void refused(ApiPaginationConfig config, String detail) {
        assertThatThrownBy(() -> validator.validate(config))
                .isInstanceOf(InvalidApiPaginationConfigException.class).hasMessageContaining(detail);
    }

    @Test
    void trimsAndDropsTheFieldsTheStrategyDoesNotUse() {
        assertThat(validator.validate(config(ApiPaginationStrategy.CURSOR, " meta.next ", " cursor ", "o", "l", 9,
                " ", 20)))
                .isEqualTo(config(ApiPaginationStrategy.CURSOR, "meta.next", "cursor", null, null, null, null, 20));
        assertThat(validator.validate(config(ApiPaginationStrategy.OFFSET, "x", "y", " offset", "limit ", 1000,
                "data", null)))
                .isEqualTo(config(ApiPaginationStrategy.OFFSET, null, null, "offset", "limit", 1000, "data", null));
        assertThat(validator.validate(config(ApiPaginationStrategy.LINK_HEADER, "x", "y", "o", "l", 9,
                "result.data", 1)))
                .isEqualTo(config(ApiPaginationStrategy.LINK_HEADER, null, null, null, null, null, "result.data", 1));
    }

    @Test
    void aStrategyIsRequired() {
        refused(null, "CURSOR, OFFSET or LINK_HEADER");
        refused(config(null, "next", "cursor", null, null, null, null, null), "CURSOR, OFFSET or LINK_HEADER");
    }

    @Test
    void eachStrategyNamesItsMissingField() {
        refused(config(ApiPaginationStrategy.CURSOR, null, "c", null, null, null, null, null), "cursor_path");
        refused(config(ApiPaginationStrategy.CURSOR, "n", " ", null, null, null, null, null), "cursor_param");
        refused(config(ApiPaginationStrategy.OFFSET, null, null, null, "l", 1, null, null), "offset_param");
        refused(config(ApiPaginationStrategy.OFFSET, null, null, "o", null, 1, null, null), "limit_param");
        refused(config(ApiPaginationStrategy.OFFSET, null, null, "same", "same", 1, null, null), "different");
    }

    @ParameterizedTest
    @CsvSource(value = {"NULL", "0", "1001"}, nullValues = "NULL")
    void pageSizeIsBounded(Integer pageSize) {
        refused(config(ApiPaginationStrategy.OFFSET, null, null, "o", "l", pageSize, null, null),
                "between 1 and 1000");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 21})
    void maxPagesIsBoundedByTheDeploymentCeiling(int maxPages) {
        refused(config(ApiPaginationStrategy.LINK_HEADER, null, null, null, null, null, null, maxPages),
                "between 1 and 20");
    }

    @ParameterizedTest
    @ValueSource(strings = {"$.data", "$", "data[0]", "data[*].id", "a..b", ".a", "a.", "a b", "*"})
    void aJsonPathExpressionIsRefused(String path) {
        refused(config(ApiPaginationStrategy.LINK_HEADER, null, null, null, null, null, path, null), "items_path");
        refused(config(ApiPaginationStrategy.CURSOR, path, "c", null, null, null, null, null), "cursor_path");
    }

    @ParameterizedTest
    @ValueSource(strings = {"next", "meta.next-cursor", "$top.next", "@odata.nextLink"})
    void plainFieldNamesAreAccepted(String path) {
        assertThat(validator.validate(config(ApiPaginationStrategy.CURSOR, path, "c", null, null, null, null, null))
                .cursorPath()).isEqualTo(path);
    }

    @Test
    void textIsBounded() {
        assertThat(validator.validate(config(ApiPaginationStrategy.CURSOR, "n", "c".repeat(255), null, null, null,
                null, null)).cursorParam()).hasSize(255);
        refused(config(ApiPaginationStrategy.CURSOR, "n", "c".repeat(256), null, null, null, null, null),
                "at most 255");
        refused(config(ApiPaginationStrategy.LINK_HEADER, null, null, null, null, null, "d".repeat(256), null),
                "at most 255");
    }
}
