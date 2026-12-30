package com.bablsoft.accessflow.security.internal.web.model;

import com.bablsoft.accessflow.core.api.SaveSavedViewCommand;
import com.bablsoft.accessflow.core.api.SavedViewList;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.Map;

/** {@code isDefault} is boxed so that leaving it out is a validation error, not an unreadable body. */
public record CreateSavedViewRequest(
        @NotBlank(message = "{validation.saved_view.list_required}")
        String list,

        @NotBlank(message = "{validation.saved_view.name_required}")
        @Size(max = 80, message = "{validation.saved_view.name_size}")
        String name,

        @NotNull(message = "{validation.saved_view.state_required}")
        Map<String, Object> state,

        @NotNull(message = "{validation.saved_view.is_default_required}")
        Boolean isDefault
) {

    public SaveSavedViewCommand toCommand() {
        return new SaveSavedViewCommand(SavedViewList.fromKey(list), name, state, isDefault);
    }
}
