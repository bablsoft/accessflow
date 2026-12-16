package com.bablsoft.accessflow.apigov.internal.web;

import jakarta.validation.constraints.Min;

/**
 * {@code refreshIntervalMinutes} {@code null} disables the scheduled refresh. The PUT is total:
 * {@code autoAcceptAdditions} {@code null} means off (#1329).
 */
public record UpdateApiSchemaRefreshPolicyRequest(
        @Min(value = 1, message = "{validation.api_schema.refresh_interval.min}")
        Integer refreshIntervalMinutes,
        Boolean autoAcceptAdditions) {

    boolean autoAcceptAdditionsOrDefault() {
        return Boolean.TRUE.equals(autoAcceptAdditions);
    }
}
