package com.bablsoft.accessflow.security.internal.web.model;

import com.bablsoft.accessflow.core.api.UserPreferencesView;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.Map;

/**
 * The caller's preference document. A null inside a value is part of that value, so the preferences
 * opt out of the application's {@code non_null} default.
 */
public record MePreferencesResponse(
        @JsonInclude(value = JsonInclude.Include.ALWAYS, content = JsonInclude.Include.ALWAYS)
        Map<String, Object> preferences,
        Instant updatedAt
) {

    public static MePreferencesResponse from(UserPreferencesView view) {
        return new MePreferencesResponse(view.preferences(), view.updatedAt());
    }
}
