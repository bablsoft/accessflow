package com.bablsoft.accessflow.core.api;

import java.util.UUID;

/** A role reduced to what a role select needs; it carries no permissions and no user count. */
public record RoleOptionView(UUID id, String name, boolean system) {
}
