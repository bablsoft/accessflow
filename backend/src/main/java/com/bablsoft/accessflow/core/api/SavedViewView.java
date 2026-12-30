package com.bablsoft.accessflow.core.api;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * A user's named view of a list.
 *
 * @param state     opaque JSON object owned by the frontend (maps, lists, strings, numbers, booleans)
 * @param isDefault whether the list opens with this view; true for at most one view per user and list
 */
public record SavedViewView(
        UUID id,
        SavedViewList list,
        String name,
        Map<String, Object> state,
        boolean isDefault,
        Instant createdAt,
        Instant updatedAt
) {}
