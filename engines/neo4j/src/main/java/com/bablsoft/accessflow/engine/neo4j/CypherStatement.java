package com.bablsoft.accessflow.engine.neo4j;

import com.bablsoft.accessflow.engine.neo4j.CypherTokenizer.Token;

import java.util.List;
import java.util.Set;

/**
 * The parsed view of a single Cypher statement: its classification, every label / relationship type
 * it references (for the host's allow-list), its node patterns (for the row-security WHERE-splice),
 * and the token stream (with source offsets into {@link #cypher()}) the splice operates on.
 *
 * @param cypher          the original submission text the token offsets index into
 * @param kind            statement class (SELECT / INSERT / UPDATE / DELETE / DDL)
 * @param references      normalized (lowercased) node labels + relationship types referenced, plus
 *                        {@link CypherQueryParser#ANY_LABEL} when it reaches something it does not name
 * @param nodePatterns    the node patterns, at any nesting depth
 * @param looseLabels     the references used anywhere but on a node of a clause: a label test, a label
 *                        write, a relationship type, a pattern inside an expression
 * @param unnamedInterior whether a variable-length or quantified path passes through nodes that no
 *                        pattern describes
 * @param unnamedRelationship whether a relationship pattern declares no type, so that it matches
 *                        relationships of any
 * @param tokens          the statement's tokens, offsets relative to {@link #cypher()}
 */
record CypherStatement(
        String cypher,
        CypherStatementKind kind,
        Set<String> references,
        List<CypherNodePattern> nodePatterns,
        Set<String> looseLabels,
        boolean unnamedInterior,
        boolean unnamedRelationship,
        List<Token> tokens) {

    /** Whether row security has to assume the statement touches nodes of any label. */
    boolean mayReachAnyLabel() {
        return unnamedInterior || nodePatterns.stream().anyMatch(CypherNodePattern::mayCarryAnyLabel);
    }

    /** Whether the statement can reach a node whose labels it does not name. */
    boolean reachesUnnamedNodes() {
        return unnamedInterior || nodePatterns.stream().anyMatch(CypherNodePattern::unnamed);
    }
}
