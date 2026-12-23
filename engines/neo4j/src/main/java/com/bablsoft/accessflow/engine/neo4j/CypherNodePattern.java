package com.bablsoft.accessflow.engine.neo4j;

import java.util.List;
import java.util.Locale;

/**
 * A node pattern {@code (variable:Label …)} found by {@link CypherPatternScanner} at any nesting
 * depth, with what {@link Neo4jRowSecurityApplier} needs to filter it or to refuse it.
 *
 * @param variable       the bound variable, or {@code null} when the node is anonymous
 * @param labels         the labels declared on the node (case-preserved)
 * @param clauseKind     what the statement does with the node
 * @param clauseKeyword  token index of the owning clause's leading keyword, or of the opening brace
 *                       of an {@code EXISTS}/{@code COUNT} block that matches without a keyword
 * @param unlabelled     whether the clause declares no label for the node, here or on another
 *                       occurrence of its variable; never true for a node it creates
 * @param unnamed        whether the node can be one whose labels the statement never names: it
 *                       declares none and does not refer to a variable bound earlier
 */
record CypherNodePattern(String variable, List<String> labels, ClauseKind clauseKind,
                         int clauseKeyword, boolean unlabelled, boolean unnamed) {

    enum ClauseKind {
        /** Selected by a {@code MATCH}, whose {@code WHERE} can take a predicate. */
        MATCH,
        /** Created by {@code CREATE} / {@code INSERT}; reads nothing. */
        CREATE,
        /** Matched or created by {@code MERGE}, which has no {@code WHERE}. */
        MERGE,
        /** Matched where no predicate can be attached: a comprehension, a predicate, a path group. */
        EXPRESSION
    }

    boolean hasVariable() {
        return variable != null && !variable.isBlank();
    }

    /**
     * Whether row security has to assume the node carries any label. In a {@code MATCH} a predicate
     * costs a bound variable nothing, so there it does not matter whether the variable is bound.
     */
    boolean mayCarryAnyLabel() {
        return unnamed || (unlabelled && clauseKind == ClauseKind.MATCH);
    }

    boolean hasLabel(String lowercased) {
        for (var label : labels) {
            if (label.toLowerCase(Locale.ROOT).equals(lowercased)) {
                return true;
            }
        }
        return false;
    }
}
