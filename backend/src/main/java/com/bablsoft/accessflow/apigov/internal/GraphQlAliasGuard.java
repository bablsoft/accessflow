package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiMaskingMatcherType;
import com.bablsoft.accessflow.apigov.api.ResolvedApiMask;
import com.bablsoft.accessflow.apigov.internal.ApiOperationMatcher.SentCall;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Whether a GraphQL call would rename a field that a dot-path mask covers.
 *
 * <p>A {@code JSON_PATH} / {@code SCHEMA_FIELD} mask finds its field by the keys of the response, and
 * in GraphQL the caller chooses those keys: {@code { user { s: ssn } }} returns {@code ssn} under
 * {@code s}, where a mask on {@code data.user.ssn} does not look. Aliasing a field on the way
 * ({@code u: user}) moves the path the same way. A {@code REGEX} mask reads the text, and is not
 * checked here.
 */
final class GraphQlAliasGuard {

    /** {@code field} is the renamed field a mask covers; null when the document cannot be read. */
    record Violation(String field) {
    }

    private GraphQlAliasGuard() {
    }

    /** Empty when the call may go out: no dot-path mask applies, or none of their fields is renamed. */
    static Optional<Violation> check(SentCall call, List<ResolvedApiMask> masks) {
        Set<String> maskedNames = new HashSet<>();
        for (var mask : masks) {
            if (mask != null && mask.fieldRef() != null
                    && (mask.matcherType() == ApiMaskingMatcherType.JSON_PATH
                    || mask.matcherType() == ApiMaskingMatcherType.SCHEMA_FIELD)) {
                for (var part : mask.fieldRef().split("\\.")) {
                    if (!part.isBlank()) {
                        maskedNames.add(part.strip());
                    }
                }
            }
        }
        if (maskedNames.isEmpty()) {
            return Optional.empty();
        }
        // A document sent any other way (URL parameter, persisted query, batch) cannot be read here.
        var aliased = ApiOperationMatcher.graphQlDocument(call).flatMap(GraphQlDocumentInspector::aliasedFields);
        if (aliased.isEmpty()) {
            return Optional.of(new Violation(null));
        }
        return aliased.get().stream().filter(maskedNames::contains).sorted().findFirst().map(Violation::new);
    }
}
