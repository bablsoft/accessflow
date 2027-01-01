package com.bablsoft.accessflow.core.api;

import java.util.UUID;

/** An active user reduced to what a user select needs; it carries no role, sign-in or attribute data. */
public record UserOptionView(UUID id, String email, String displayName, PrincipalType principalType) {
}
