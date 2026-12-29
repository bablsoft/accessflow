package com.bablsoft.accessflow.core.api;

import java.time.Instant;
import java.util.Map;

/**
 * A user's preference document.
 *
 * @param preferences key to JSON value (maps, lists, strings, numbers, booleans); never null
 * @param updatedAt   the last write, or null when the user has never written a preference
 */
public record UserPreferencesView(Map<String, Object> preferences, Instant updatedAt) {}
