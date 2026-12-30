package com.bablsoft.accessflow.security.internal.web.model;

import com.bablsoft.accessflow.core.api.SaveSavedViewCommand;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.Map;

/** A full replacement. The list is not part of it: a view stays on the list it was created for. */
public record UpdateSavedViewRequest(
        @NotBlank(message = "{validation.saved_view.name_required}")
        @Size(max = 80, message = "{validation.saved_view.name_size}")
        String name,

        @NotNull(message = "{validation.saved_view.state_required}")
        Map<String, Object> state,

        @NotNull(message = "{validation.saved_view.is_default_required}")
        Boolean isDefault
) {

    public SaveSavedViewCommand toCommand() {
        return new SaveSavedViewCommand(null, name, state, isDefault);
    }
}
