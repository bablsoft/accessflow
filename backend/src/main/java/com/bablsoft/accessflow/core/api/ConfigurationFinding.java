package com.bablsoft.accessflow.core.api;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * One thing a {@link ConfigurationCheck} found wrong.
 *
 * @param subjectId   the affected object, or null when the finding is about the whole installation
 * @param subjectName the affected object's display name, or null as above
 * @param args        values the client puts into its own text; null means none. Neither keys nor
 *                    values may be null — leave out an argument that has no value. Every holder of
 *                    {@link Permission#SETUP_PROGRESS_VIEW} reads them, so never a secret
 */
public record ConfigurationFinding(
        ConfigurationCheck check,
        UUID subjectId,
        String subjectName,
        Map<String, String> args) {

    public ConfigurationFinding {
        Objects.requireNonNull(check, "check");
        args = args == null ? Map.of() : Map.copyOf(args);
    }
}
