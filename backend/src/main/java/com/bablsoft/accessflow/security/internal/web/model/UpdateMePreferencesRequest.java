package com.bablsoft.accessflow.security.internal.web.model;

import jakarta.validation.constraints.NotNull;

import java.util.Map;

public record UpdateMePreferencesRequest(
        @NotNull(message = "{validation.me_preferences.required}") Map<String, Object> preferences
) {}
