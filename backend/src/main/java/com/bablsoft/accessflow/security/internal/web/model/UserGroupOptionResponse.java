package com.bablsoft.accessflow.security.internal.web.model;

import com.bablsoft.accessflow.core.api.UserGroupOptionView;

import java.util.UUID;

public record UserGroupOptionResponse(UUID id, String name) {

    public static UserGroupOptionResponse from(UserGroupOptionView view) {
        return new UserGroupOptionResponse(view.id(), view.name());
    }
}
