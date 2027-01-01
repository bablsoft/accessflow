package com.bablsoft.accessflow.security.internal.web.model;

import com.bablsoft.accessflow.core.api.RoleOptionView;

import java.util.UUID;

public record RoleOptionResponse(UUID id, String name, boolean system) {

    public static RoleOptionResponse from(RoleOptionView view) {
        return new RoleOptionResponse(view.id(), view.name(), view.system());
    }
}
