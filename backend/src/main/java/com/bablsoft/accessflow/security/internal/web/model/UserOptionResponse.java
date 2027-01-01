package com.bablsoft.accessflow.security.internal.web.model;

import com.bablsoft.accessflow.core.api.PrincipalType;
import com.bablsoft.accessflow.core.api.UserOptionView;

import java.util.UUID;

public record UserOptionResponse(UUID id, String email, String displayName, PrincipalType principalType) {

    public static UserOptionResponse from(UserOptionView view) {
        return new UserOptionResponse(view.id(), view.email(), view.displayName(), view.principalType());
    }
}
