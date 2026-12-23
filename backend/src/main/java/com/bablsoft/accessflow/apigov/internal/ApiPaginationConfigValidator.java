package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiPaginationConfig;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStrategy;
import com.bablsoft.accessflow.apigov.api.InvalidApiPaginationConfigException;
import com.bablsoft.accessflow.apigov.internal.config.ApigovRequestProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

/**
 * Write-time rules of a pagination config (#980), shared by the per-operation config and the connector
 * default. Paths use the masker's dot-path grammar, so a JSONPath expression is refused here rather than
 * silently matching nothing at execution.
 */
@Component
@RequiredArgsConstructor
class ApiPaginationConfigValidator {

    static final int MAX_PAGE_SIZE = 1000;
    static final int MAX_TEXT_LENGTH = 255;

    private static final Pattern DOT_PATH = Pattern.compile("[^.\\s\\[\\]*]+(\\.[^.\\s\\[\\]*]+)*");

    private final ApigovRequestProperties properties;
    private final MessageSource messageSource;

    /** Returns the config trimmed and without the fields its strategy does not use. */
    ApiPaginationConfig validate(ApiPaginationConfig config) {
        if (config == null || config.strategy() == null) {
            throw invalid("strategy_required");
        }
        var itemsPath = isBlank(config.itemsPath()) ? null : dotPath("items_path", config.itemsPath());
        var maxPages = config.maxPages();
        if (maxPages != null && (maxPages < 1 || maxPages > properties.paginationMaxPages())) {
            throw invalid("max_pages_range", Integer.toString(properties.paginationMaxPages()));
        }
        return switch (config.strategy()) {
            case CURSOR -> new ApiPaginationConfig(ApiPaginationStrategy.CURSOR,
                    dotPath("cursor_path", required(config, "cursor_path", config.cursorPath())),
                    required(config, "cursor_param", config.cursorParam()),
                    null, null, null, itemsPath, maxPages);
            case OFFSET -> offset(config, itemsPath);
            case LINK_HEADER -> new ApiPaginationConfig(ApiPaginationStrategy.LINK_HEADER,
                    null, null, null, null, null, itemsPath, maxPages);
        };
    }

    InvalidApiPaginationConfigException invalid(String key, Object... args) {
        return new InvalidApiPaginationConfigException(messageSource.getMessage(
                "error.api_pagination." + key, args, LocaleContextHolder.getLocale()));
    }

    private ApiPaginationConfig offset(ApiPaginationConfig config, String itemsPath) {
        var offsetParam = required(config, "offset_param", config.offsetParam());
        var limitParam = required(config, "limit_param", config.limitParam());
        if (offsetParam.equals(limitParam)) {
            throw invalid("params_equal");
        }
        var pageSize = config.pageSize();
        if (pageSize == null || pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw invalid("page_size_range", Integer.toString(MAX_PAGE_SIZE));
        }
        return new ApiPaginationConfig(ApiPaginationStrategy.OFFSET, null, null, offsetParam, limitParam,
                pageSize, itemsPath, config.maxPages());
    }

    private String required(ApiPaginationConfig config, String field, String value) {
        if (isBlank(value)) {
            throw invalid("field_required", field, config.strategy().name());
        }
        return bounded(field, value.strip());
    }

    private String dotPath(String field, String value) {
        var path = bounded(field, value.strip());
        if (!DOT_PATH.matcher(path).matches() || path.equals("$") || path.startsWith("$.")) {
            throw invalid("path_invalid", field);
        }
        return path;
    }

    private String bounded(String field, String value) {
        if (value.length() > MAX_TEXT_LENGTH) {
            throw invalid("field_too_long", field, Integer.toString(MAX_TEXT_LENGTH));
        }
        return value;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
