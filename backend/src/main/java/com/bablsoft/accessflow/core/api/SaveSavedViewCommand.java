package com.bablsoft.accessflow.core.api;

import java.util.Map;

/**
 * The content of a saved view.
 *
 * @param list the list the view belongs to; only read when the view is created
 */
public record SaveSavedViewCommand(
        SavedViewList list,
        String name,
        Map<String, Object> state,
        boolean isDefault
) {}
