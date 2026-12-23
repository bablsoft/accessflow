package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiPaginationConfig;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStrategy;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;

import java.util.Map;

/**
 * A pagination config as sent by an admin (#980). The per-strategy rules are the service's. The app
 * mapper ignores unknown properties, so {@code unrecognized} must stay empty: a misspelled key would
 * otherwise turn a connector default into {@code {}}, which clears it.
 */
public record ApiPaginationConfigRequest(
        ApiPaginationStrategy strategy,
        String cursorPath,
        String cursorParam,
        String offsetParam,
        String limitParam,
        Integer pageSize,
        String itemsPath,
        Integer maxPages,

        @JsonAnySetter
        @Schema(hidden = true)
        @Size(max = 0, message = "{validation.api_pagination.unknown_field}")
        Map<String, Object> unrecognized) {

    ApiPaginationConfig toConfig() {
        return new ApiPaginationConfig(strategy, cursorPath, cursorParam, offsetParam, limitParam, pageSize,
                itemsPath, maxPages);
    }
}
