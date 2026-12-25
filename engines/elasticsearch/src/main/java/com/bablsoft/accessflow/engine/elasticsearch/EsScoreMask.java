package com.bablsoft.accessflow.engine.elasticsearch;

import tools.jackson.databind.JsonNode;

import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Decides whether the {@code _score} of a search is computed from a masked field. The result
 * mapper masks a field of {@code _source} by its path; the score is the one returned value that
 * carries no path, so it is decided from the request: the fields its scoring clauses read, each
 * followed through the index mapping to the fields behind an alias or a {@code copy_to} target.
 *
 * @param policyIds the policies of the masked fields the score reads (none for a
 *                  restricted-columns entry, which has no policy)
 */
record EsScoreMask(Set<UUID> policyIds) {

    /**
     * @param userQuery the query as submitted, before row security wraps it (its filter adds
     *                  nothing to the score)
     * @param mapping   fetches the mapping of the searched indices; asked only when a scoring
     *                  clause names a field
     * @return the mask of the score, or {@code null} when it reads no masked field
     */
    static EsScoreMask of(JsonNode userQuery, EsMaskMatcher matcher, Supplier<JsonNode> mapping) {
        if (!matcher.hasRules()) {
            return null;
        }
        var reads = EsScoreReads.of(userQuery);
        if (reads.nothing()) {
            return null;
        }
        if (reads.everyField()) {
            return new EsScoreMask(matcher.allPolicyIds());
        }
        EsFieldLineage lineage;
        try {
            lineage = EsFieldLineage.of(mapping.get());
        } catch (SearchTransportException | EsJson.JsonException ex) {
            // Without the mapping a name may be an alias of a masked field: hide the score.
            return new EsScoreMask(matcher.allPolicyIds());
        }
        var expanded = lineage.expand(reads.names());
        if (expanded.unknown()) {
            return new EsScoreMask(matcher.allPolicyIds());
        }
        var policyIds = matcher.policiesRead(expanded.names());
        return policyIds == null ? null : new EsScoreMask(policyIds);
    }
}
