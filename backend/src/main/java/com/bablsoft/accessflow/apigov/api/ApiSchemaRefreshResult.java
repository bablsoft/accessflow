package com.bablsoft.accessflow.apigov.api;

import java.util.UUID;

/**
 * Outcome of a refresh: {@code revisionId} is {@code null} when the fetched catalog was {@code unchanged}.
 * {@code autoAccepted} is {@code true} when the schema's auto-accept opt-in made the revision the
 * governed catalog (#1329).
 */
public record ApiSchemaRefreshResult(UUID revisionId, int findingCount, boolean unchanged, boolean autoAccepted) {

    public static ApiSchemaRefreshResult unchangedResult() {
        return new ApiSchemaRefreshResult(null, 0, true, false);
    }
}
