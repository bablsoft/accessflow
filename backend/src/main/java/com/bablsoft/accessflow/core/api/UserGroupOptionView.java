package com.bablsoft.accessflow.core.api;

import java.util.UUID;

/** A user group reduced to what a group select needs; it carries no description and no members. */
public record UserGroupOptionView(UUID id, String name) {
}
