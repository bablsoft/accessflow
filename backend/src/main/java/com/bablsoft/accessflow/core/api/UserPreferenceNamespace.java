package com.bablsoft.accessflow.core.api;

import java.util.Arrays;
import java.util.Optional;

/**
 * The first segment of a key in a user's preference document (#1503). The owner of a namespace
 * validates its own values in the UI; the server only checks that the namespace is known.
 */
public enum UserPreferenceNamespace {

    UI("ui"),
    NAV("nav"),
    DASHBOARD("dashboard"),
    ONBOARDING("onboarding"),
    EDITOR("editor"),
    LISTS("lists"),
    SEARCH("search"),
    DATASOURCES("datasources");

    private final String prefix;

    UserPreferenceNamespace(String prefix) {
        this.prefix = prefix;
    }

    public String prefix() {
        return prefix;
    }

    public static Optional<UserPreferenceNamespace> fromPrefix(String prefix) {
        return Arrays.stream(values()).filter(n -> n.prefix.equals(prefix)).findFirst();
    }
}
