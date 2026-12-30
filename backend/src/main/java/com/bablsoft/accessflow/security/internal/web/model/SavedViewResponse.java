package com.bablsoft.accessflow.security.internal.web.model;

import com.bablsoft.accessflow.core.api.SavedViewView;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * A saved view of the caller. A null inside the state is part of it, so the state opts out of the
 * application's {@code non_null} default.
 */
public record SavedViewResponse(
        UUID id,
        String list,
        String name,
        boolean isDefault,
        @JsonInclude(value = JsonInclude.Include.ALWAYS, content = JsonInclude.Include.ALWAYS)
        Map<String, Object> state,
        Instant createdAt,
        Instant updatedAt
) {

    public static SavedViewResponse from(SavedViewView view) {
        return new SavedViewResponse(view.id(), view.list().key(), view.name(), view.isDefault(), view.state(),
                view.createdAt(), view.updatedAt());
    }
}
