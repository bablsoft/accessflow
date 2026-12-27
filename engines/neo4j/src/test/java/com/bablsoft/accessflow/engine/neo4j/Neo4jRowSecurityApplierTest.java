package com.bablsoft.accessflow.engine.neo4j;

import com.bablsoft.accessflow.core.api.RowSecurityClassification;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.RowSecurityOutcome;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.EnumSource.Mode;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class Neo4jRowSecurityApplierTest {

    private final CypherQueryParser parser = new CypherQueryParser(TestMessages.keyEcho());
    private final Neo4jRowSecurityApplier applier = new Neo4jRowSecurityApplier(TestMessages.keyEcho());

    private static final UUID POLICY = UUID.randomUUID();

    private RowSecurityDirective directive(String label, String column, RowSecurityOperator op,
                                          Object... values) {
        return new RowSecurityDirective(POLICY, label, column, op, List.of(values));
    }

    private Neo4jRowSecurityApplier.Applied apply(String cypher, RowSecurityDirective... directives) {
        return applier.apply(parser.parseStatement(cypher), List.of(directives));
    }

    @Test
    void splicesWhereIntoMatchWithoutExistingWhere() {
        var applied = apply("MATCH (u:User) RETURN u",
                directive("User", "region", RowSecurityOperator.EQUALS, "EU"));
        assertThat(applied.cypher()).contains("WHERE (u.region = $af_rls_0)").contains("RETURN u");
        assertThat(applied.parameters()).containsEntry("af_rls_0", "EU");
        assertThat(applied.appliedPolicyIds()).containsExactly(POLICY);
    }

    @Test
    void andsPredicateOntoExistingWhere() {
        var applied = apply("MATCH (u:User) WHERE u.active = true RETURN u",
                directive("User", "region", RowSecurityOperator.EQUALS, "EU"));
        assertThat(applied.cypher())
                .contains("WHERE (")
                .contains("u.active = true")
                .contains("AND (u.region = $af_rls_0)");
    }

    @Test
    void usesNeverConcatenatedNamedParametersForEveryOperator() {
        var applied = apply("MATCH (u:User) RETURN u",
                directive("User", "tier", RowSecurityOperator.IN, "gold", "silver"));
        assertThat(applied.cypher()).contains("u.tier IN $af_rls_0");
        assertThat(applied.parameters()).containsEntry("af_rls_0", List.of("gold", "silver"));
    }

    @Test
    void rendersNotInAsNegatedMembership() {
        var applied = apply("MATCH (u:User) RETURN u",
                directive("User", "tier", RowSecurityOperator.NOT_IN, "banned"));
        assertThat(applied.cypher())
                .contains("(u.tier STARTS WITH '' AND NOT (u.tier IN $af_rls_0))");
        assertThat(applied.parameters()).containsEntry("af_rls_0", List.of("banned"));
    }

    @Test
    void aNegatedComparisonAlsoRequiresTheTextThePolicyCarries() {
        // Cypher answers 5 <> '5' with true: without the test a number passes every such policy.
        var applied = apply("MATCH (u:User) RETURN u",
                directive("User", "tier", RowSecurityOperator.NOT_EQUALS, "banned"));
        assertThat(applied.cypher())
                .contains("WHERE ((u.tier STARTS WITH '' AND u.tier <> $af_rls_0))");
        assertThat(applied.parameters()).containsEntry("af_rls_0", "banned");
    }

    @Test
    void aNegatedComparisonWithAValueThatIsNotTextIsRefused() {
        assertThatThrownBy(() -> apply("MATCH (u:User) RETURN u",
                directive("User", "tier", RowSecurityOperator.NOT_EQUALS, 5)))
                .isInstanceOf(UnrewritableRowSecurityException.class);
        assertThatThrownBy(() -> apply("MATCH (u:User) RETURN u",
                directive("User", "tier", RowSecurityOperator.NOT_IN, "a", 5)))
                .isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void combinesMultipleDirectivesForTheSameClauseWithAnd() {
        var applied = apply("MATCH (u:User) RETURN u",
                directive("User", "region", RowSecurityOperator.EQUALS, "EU"),
                directive("User", "tier", RowSecurityOperator.GREATER_THAN, 2));
        assertThat(applied.cypher()).contains("u.region = $af_rls_0 AND u.tier > $af_rls_1");
        assertThat(applied.parameters()).containsEntry("af_rls_0", "EU").containsEntry("af_rls_1", 2);
    }

    @Test
    void filtersUpdatesAndDeletesThroughTheMatch() {
        assertThat(apply("MATCH (u:User) SET u.x = 1",
                directive("User", "region", RowSecurityOperator.EQUALS, "EU")).cypher())
                .contains("WHERE (u.region = $af_rls_0)").contains("SET u.x = 1");
        assertThat(apply("MATCH (u:User) DETACH DELETE u",
                directive("User", "region", RowSecurityOperator.EQUALS, "EU")).cypher())
                .contains("WHERE (u.region = $af_rls_0)").contains("DETACH DELETE u");
    }

    @Test
    void backtickQuotesNonSimplePropertyNames() {
        var applied = apply("MATCH (u:User) RETURN u",
                directive("User", "home region", RowSecurityOperator.EQUALS, "EU"));
        assertThat(applied.cypher()).contains("u.`home region` = $af_rls_0");
    }

    @ParameterizedTest
    @EnumSource(value = RowSecurityOperator.class, names = "IS_NULL", mode = Mode.EXCLUDE)
    void failsClosedWithAnAlwaysFalsePredicateWhenValuesAreEmpty(RowSecurityOperator operator) {
        // An empty values list is the documented fail-closed signal (an unresolvable :user.groups
        // for a user in no groups, a missing attribute). Every operator must deny, and the negated
        // ones are the trap: "NOT (u.tier IN [])" matches every node in Cypher.
        var applied = apply("MATCH (u:User) RETURN u", directive("User", "tier", operator));
        assertThat(applied.cypher()).contains("WHERE (false)").contains("RETURN u");
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.appliedPolicyIds()).containsExactly(POLICY);
    }

    @Test
    void andsTheAlwaysFalsePredicateOntoAnExistingWhere() {
        var applied = apply("MATCH (u:User) WHERE u.active = true RETURN u",
                directive("User", "tier", RowSecurityOperator.NOT_IN));
        assertThat(applied.cypher()).contains("u.active = true").contains("AND (false)");
        assertThat(applied.cypher()).doesNotContain("$af_rls_");
    }

    @Test
    void failsClosedOnTheUnsupportedUnaryIsNullOperator() {
        assertThatThrownBy(() -> apply("MATCH (u:User) RETURN u",
                new RowSecurityDirective(POLICY, "User", "deleted_at", RowSecurityOperator.IS_NULL,
                        List.of())))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_neo4j_unrewritable");
    }

    @Test
    void failsClosedOnAnonymousPoliciedNode() {
        assertThatThrownBy(() -> apply("MATCH (:User) RETURN 1",
                directive("User", "region", RowSecurityOperator.EQUALS, "EU")))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_neo4j_unrewritable");
    }

    @Test
    void failsClosedWhenLabelOnlyInWherePredicate() {
        // User appears only inside a pattern predicate, never as a clause-level MATCH binding.
        assertThatThrownBy(() -> apply("MATCH (n) WHERE (n)-->(:User) RETURN n",
                directive("User", "region", RowSecurityOperator.EQUALS, "EU")))
                .isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void rejectsWriteCreatingAPoliciedLabel() {
        assertThatThrownBy(() -> apply("CREATE (u:User {id: 1})",
                directive("User", "region", RowSecurityOperator.EQUALS, "EU")))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_neo4j_insert_unsupported");
        assertThatThrownBy(() -> apply("MERGE (u:User {id: 1})",
                directive("User", "region", RowSecurityOperator.EQUALS, "EU")))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_neo4j_insert_unsupported");
    }

    @Test
    void leavesQueryUntouchedWhenNoDirectiveTargetsAReferencedLabel() {
        var applied = apply("MATCH (u:User) RETURN u",
                directive("Account", "region", RowSecurityOperator.EQUALS, "EU"));
        assertThat(applied.cypher()).isEqualTo("MATCH (u:User) RETURN u");
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.appliedPolicyIds()).isEmpty();
    }

    @Test
    void leavesDdlUntouched() {
        var applied = apply("CREATE INDEX i FOR (u:User) ON (u.id)",
                directive("User", "region", RowSecurityOperator.EQUALS, "EU"));
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.appliedPolicyIds()).isEmpty();
    }

    @Test
    void splicesEachMatchClauseThatBindsThePoliciedLabel() {
        var applied = apply("MATCH (u:User) WITH u MATCH (v:User) RETURN u, v",
                directive("User", "region", RowSecurityOperator.EQUALS, "EU"));
        assertThat(applied.cypher()).contains("u.region = $af_rls_0").contains("v.region = $af_rls_1");
    }

    // ---- offline classification (AF-630) --------------------------------------------------------

    private RowSecurityClassification classify(String cypher, RowSecurityDirective... directives) {
        return applier.classify("neo4j", parser.parseStatement(cypher), List.of(directives));
    }

    @Test
    void classifyReportsNotApplicableWhenNoDirectiveTargetsAReferencedLabel() {
        var result = classify("MATCH (u:User) RETURN u",
                directive("Account", "region", RowSecurityOperator.EQUALS, "EU"));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
        assertThat(result.engineId()).isEqualTo("neo4j");
        assertThat(result.appliedPolicyIds()).isEmpty();
        assertThat(result.reason()).isNull();
    }

    @Test
    void classifyReportsNotApplicableForNoDirectivesAtAll() {
        assertThat(classify("MATCH (u:User) RETURN u").outcome())
                .isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
    }

    @Test
    void classifyReportsNotApplicableForDdlWhichIsNeverFiltered() {
        assertThat(classify("CREATE INDEX i FOR (u:User) ON (u.id)",
                directive("User", "region", RowSecurityOperator.EQUALS, "EU")).outcome())
                .isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
    }

    @Test
    void classifyReportsAppliedWithThePolicyIdsThatWouldTakeEffect() {
        var result = classify("MATCH (u:User) WHERE u.active = true RETURN u",
                directive("User", "region", RowSecurityOperator.EQUALS, "EU"));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.APPLIED);
        assertThat(result.appliedPolicyIds()).containsExactly(POLICY);
        assertThat(result.reason()).isNull();
    }

    @Test
    void classifyReportsDenyAllWhenADirectiveResolvedToNoValues() {
        var result = classify("MATCH (u:User) RETURN u",
                new RowSecurityDirective(POLICY, "User", "tier", RowSecurityOperator.IN, List.of()));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.DENY_ALL);
        assertThat(result.appliedPolicyIds()).containsExactly(POLICY);
    }

    @Test
    void classifyReportsDenyAllForAScalarOperatorWithNoValue() {
        // Since #959 an empty values list is spliced as an always-false predicate under every
        // operator rather than rejected, so the honest classification is deny-all: the query runs
        // and the submitter sees nothing. It used to fail closed.
        var result = classify("MATCH (u:User) RETURN u",
                new RowSecurityDirective(POLICY, "User", "region", RowSecurityOperator.EQUALS,
                        List.of()));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.DENY_ALL);
        assertThat(result.appliedPolicyIds()).containsExactly(POLICY);
    }

    @Test
    void classifyReportsDenyAllForANegatedOperatorWithNoValue() {
        // The exact shape #959 fixed: "NOT (x IN [])" used to match every node. It must read as
        // deny-all, never as applied-and-filtered.
        var result = classify("MATCH (u:User) RETURN u",
                new RowSecurityDirective(POLICY, "User", "tier", RowSecurityOperator.NOT_IN,
                        List.of()));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.DENY_ALL);
    }

    @Test
    void classifyReportsFailClosedForUnaryIsNullWhichCypherCannotSplice() {
        // Cypher has no unary splice: IS_NULL takes the value-less scalar path and is rejected, so
        // the honest classification is fail-closed rather than deny-all or applied.
        assertThat(classify("MATCH (u:User) RETURN u",
                new RowSecurityDirective(POLICY, "User", "deleted_at", RowSecurityOperator.IS_NULL,
                        List.of())).outcome())
                .isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
    }

    @Test
    void classifyReportsFailClosedForAnOperatorTheFragmentSwitchDoesNotHandle() {
        // The switch's default branch fails closed silently; classification must surface that.
        var result = classify("MATCH (u:User) RETURN u",
                directive("User", "deleted_at", RowSecurityOperator.IS_NULL, "ignored"));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason()).contains("error.row_security_neo4j_unrewritable");
    }

    @Test
    void classifyReportsFailClosedForAnAnonymousPoliciedNode() {
        var result = classify("MATCH (:User) RETURN 1",
                directive("User", "region", RowSecurityOperator.EQUALS, "EU"));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason()).contains("error.row_security_neo4j_unrewritable");
    }

    @Test
    void classifyReportsFailClosedWhenTheLabelOnlyAppearsInAWherePredicate() {
        var result = classify("MATCH (n) WHERE (n)-->(:User) RETURN n",
                directive("User", "region", RowSecurityOperator.EQUALS, "EU"));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason()).contains("error.row_security_neo4j_unrewritable");
    }

    @Test
    void classifyReportsFailClosedForAWriteCreatingAPoliciedLabel() {
        var created = classify("CREATE (u:User {id: 1})",
                directive("User", "region", RowSecurityOperator.EQUALS, "EU"));
        assertThat(created.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(created.reason()).contains("error.row_security_neo4j_insert_unsupported");
        var merged = classify("MERGE (u:User {id: 1})",
                directive("User", "region", RowSecurityOperator.EQUALS, "EU"));
        assertThat(merged.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(merged.reason()).contains("error.row_security_neo4j_insert_unsupported");
    }

    @Test
    void classifyNeverMutatesTheStatementItInspects() {
        var statement = parser.parseStatement("MATCH (u:User) RETURN u");
        var result = applier.classify("neo4j", statement,
                List.of(directive("User", "region", RowSecurityOperator.EQUALS, "EU")));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.APPLIED);
        assertThat(statement.cypher()).isEqualTo("MATCH (u:User) RETURN u");
    }

    @Test
    void rejectsAGqlInsertOfAPoliciedLabelLikeACreate() {
        assertThat(List.of("INSERT (u:User {id: 1})", "MATCH (a:Audit) INSERT (u:User {id: 1})",
                "MATCH (u:User) WITH count(u) AS c INSERT (n:User {id: 1}) RETURN c"))
                .allSatisfy(cypher -> assertThatThrownBy(() -> apply(cypher,
                        directive("User", "region", RowSecurityOperator.EQUALS, "EU"))).as(cypher)
                        .isInstanceOf(UnrewritableRowSecurityException.class)
                        .hasMessageContaining("error.row_security_neo4j_insert_unsupported"));
    }

    @Test
    void thePredicateGoesBeforeAFollowingInsert() {
        assertThat(apply("MATCH (u:User) INSERT (:Audit {id: 1})",
                directive("User", "region", RowSecurityOperator.EQUALS, "EU")).cypher())
                .containsSubsequence("MATCH (u:User)", "WHERE", "INSERT (:Audit");
    }

    // ---- nested patterns, name-like path variables and unnamed nodes -----------------------------

    private static final String UNLESS_USER = "none(af_rls_label IN labels(%s) WHERE"
            + " toLower(af_rls_label) = $af_rls_0) OR %s.region = $af_rls_1";

    private RowSecurityDirective euUsers() {
        return directive("User", "region", RowSecurityOperator.EQUALS, "EU");
    }

    private void assertRefused(String messageKey, String... statements) {
        assertThat(List.of(statements)).allSatisfy(cypher ->
                assertThatThrownBy(() -> apply(cypher, euUsers())).as(cypher)
                        .isInstanceOf(UnrewritableRowSecurityException.class)
                        .hasMessageContaining(messageKey));
    }

    @Test
    void filtersAMatchNestedInASubquery() {
        assertThat(apply("MATCH (s:User) CALL { MATCH (z:User) RETURN z } RETURN z.id", euUsers()).cypher())
                .isEqualTo("MATCH (s:User)  WHERE (s.region = $af_rls_0) CALL { MATCH (z:User)"
                        + "  WHERE (z.region = $af_rls_1) RETURN z } RETURN z.id");
        assertThat(apply("CALL { MATCH (z:User) WHERE z.a = 1 OR z.b = 2 DELETE z }", euUsers()).cypher())
                .isEqualTo("CALL { MATCH (z:User) WHERE ( z.a = 1 OR z.b = 2 ) AND"
                        + " (z.region = $af_rls_0) DELETE z }");
        assertThat(apply("RETURN COLLECT { MATCH (v:User) RETURN v.name }", euUsers()).cypher())
                .contains("(v:User)  WHERE (v.region = $af_rls_0) RETURN v.name }");
    }

    @Test
    void filtersTheImplicitMatchOfAnExistsOrCountSubquery() {
        assertThat(apply("RETURN COUNT { (x:User) } AS c", euUsers()).cypher())
                .isEqualTo("RETURN COUNT { (x:User)  WHERE (x.region = $af_rls_0) } AS c");
        assertThat(apply("RETURN EXISTS { (x:User) WHERE x.id = 1 } AS e", euUsers()).cypher())
                .contains("WHERE ( x.id = 1 ) AND (x.region = $af_rls_0) }");
    }

    @Test
    void refusesANestedWriteOfAPoliciedLabel() {
        assertRefused("error.row_security_neo4j_insert_unsupported",
                "MATCH (s:User) CALL { CREATE (:User) }",
                "FOREACH (i IN [1] | CREATE (:User {id: i}))",
                "MATCH (s:User) CALL { MERGE (x:User {id: 1}) }");
    }

    @Test
    void filtersAPathVariableNamedLikeAClause() {
        for (var name : List.of("on", "skip", "limit", "with", "set", "where", "match")) {
            assertThat(apply("MATCH (s:User) MATCH " + name + " = (z:User) DETACH DELETE z", euUsers())
                    .cypher()).as(name).contains(name + " = (z:User)  WHERE (z.region = $af_rls_1)");
        }
        assertThat(apply("MATCH (s:User), on = (z:User) RETURN z.id", euUsers()).cypher())
                .contains("WHERE (s.region = $af_rls_0 AND z.region = $af_rls_1)");
    }

    @Test
    void filtersTheIsLabelForm() {
        assertThat(apply("MATCH (n IS User) RETURN n", euUsers()).cypher())
                .contains("WHERE (n.region = $af_rls_0)");
        assertRefused("error.row_security_neo4j_unrewritable", "MATCH (IS User) RETURN 1");
    }

    @Test
    void anUnlabelledNodeKeepsEveryNodeThePolicyDoesNotCover() {
        var applied = apply("MATCH (n) RETURN n", euUsers());
        assertThat(applied.cypher()).contains("WHERE ((" + UNLESS_USER.formatted("n", "n") + "))");
        assertThat(applied.parameters()).containsEntry("af_rls_0", "user").containsEntry("af_rls_1", "EU");
        assertThat(applied.appliedPolicyIds()).containsExactly(POLICY);
        assertThat(apply("MATCH (a:Audit)-[:SEEN]->(x) RETURN x", euUsers()).cypher())
                .contains(UNLESS_USER.formatted("x", "x")).doesNotContain("labels(a)");
        assertThat(apply("MATCH (a:Audit) CALL { MATCH (a) RETURN a AS z } RETURN z", euUsers()).cypher())
                .contains(UNLESS_USER.formatted("a", "a"));
    }

    @Test
    void anUnresolvedPolicyValueStillShowsNodesThePolicyDoesNotCover() {
        var applied = apply("MATCH (n) RETURN n", directive("User", "region", RowSecurityOperator.IN));
        assertThat(applied.cypher()).contains("OR false");
        assertThat(classify("MATCH (n) RETURN n", directive("User", "region", RowSecurityOperator.IN))
                .outcome()).isEqualTo(RowSecurityOutcome.APPLIED);
    }

    @Test
    void refusesANodeItCannotAttachThePredicateTo() {
        assertRefused("error.row_security_neo4j_unrewritable",
                "MATCH (a:Audit)-[:SEEN]->() RETURN a",
                "MATCH (a:Audit) RETURN [(a)-[:SEEN]->(x) | x.name]",
                "MATCH (a:Audit) WHERE (a)-->() RETURN a",
                "MATCH p = (a:Audit)-[*1..3]-(b:Audit) RETURN p",
                "MATCH p = (a:Audit)-[:SEEN*]->(b:Audit) RETURN p",
                "MATCH p = (a:Audit)-[:SEEN]->{1,3}(b:Audit) RETURN p",
                "MATCH p = (a:Audit)-->+(b:Audit) RETURN p",
                "MATCH ((x)-[:SEEN]->(y)){1,3} RETURN x",
                "MATCH p = shortestPath((a:Audit)-[:SEEN*]-(b:User)) RETURN p",
                "MATCH (a:Audit) MATCH p = shortestPath((a)-[:SEEN]-(x)) RETURN x",
                "MERGE (x {id: 1}) RETURN x",
                "MATCH (a:Audit) WITH count(*) AS c MERGE (a) RETURN a",
                "MATCH (a:Audit) UNWIND [1] AS starts WITH starts MERGE (a) RETURN a",
                "MATCH (a:Audit) CALL { MERGE (a) RETURN a AS z } RETURN z",
                "FOREACH (i IN [1] | MERGE (x {id: i}) SET x.a = 1)",
                "MATCH (a:Audit) RETURN a UNION MERGE (a) RETURN a");
    }

    @Test
    void refusesAPoliciedLabelUsedOutsideAFilteredPattern() {
        assertRefused("error.row_security_neo4j_unrewritable",
                "MATCH (u:User) WHERE EXISTS { MATCH (a:Audit) WHERE a:User RETURN 1 } RETURN u",
                "MATCH (u:User) SET u:User",
                "MATCH (a:Audit) SET a IS User",
                "MATCH (a:Audit) CALL (a) { SET a:User }",
                "MATCH (u:User) RETURN [(u)-[:KNOWS]->(v:User) | v.name]",
                "MATCH (u:User) RETURN size([(u)-[:KNOWS]->(v IS User) | v.name])");
    }

    @Test
    void aBoundVariableIsNotRefusedWhereNoPredicateFits() {
        assertThat(List.of(
                "MATCH (a:Audit) WITH a AS b, 1 AS c MERGE (b)-[:SEEN]->(:Audit {id: 1})",
                "MATCH (a:Audit) WITH * MERGE (a)-[:SEEN]->(:Audit {id: 1})",
                "MATCH (a:Audit) WITH DISTINCT a MERGE (a)-[:SEEN]->(:Audit {id: 1})",
                "CALL { MATCH (a:Audit) RETURN a } MERGE (a)-[:SEEN]->(:Audit {id: 1})",
                "MATCH (a:Audit) CALL { WITH a MERGE (a)-[:SEEN]->(:Audit {id: 1}) }",
                "MATCH (a:Audit) CALL (a) { MERGE (a)-[:SEEN]->(:Audit {id: 1}) }",
                "MATCH (a:Audit) CALL (*) { MERGE (a)-[:SEEN]->(:Audit {id: 1}) }",
                "MATCH (a:Audit) WHERE (a)-[:SEEN]->(:Audit) RETURN [(a)-[:SEEN]->(b:Audit) | b.id]",
                "MATCH (a:Audit) WITH a WHERE (a)-[:SEEN]->(:Audit) RETURN a",
                "MATCH (a:Audit) RETURN a ORDER BY size([(a)-[:SEEN]->(b:Audit) | b.id])",
                "MATCH (a:Audit) WHERE EXISTS { (b:Audit) WHERE (b)-[:SEEN]->(:Audit) } RETURN a",
                "MATCH (a:Audit) CREATE (a)-[:SEEN]->(b {id: 1})"))
                .allSatisfy(cypher -> {
                    assertThat(apply(cypher, euUsers()).cypher()).as(cypher).isEqualTo(cypher);
                    assertThat(classify(cypher, euUsers()).outcome()).as(cypher)
                            .isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
                });
    }

    @Test
    void anUnlabelledMatchNodeIsFilteredEvenWhenItsVariableLooksBound() {
        assertThat(List.of(
                "RETURN [v IN COLLECT { MATCH (v) RETURN v.name } | v] AS n",
                "RETURN any(v IN COLLECT { MATCH (v) RETURN v.name } WHERE v = 'x') AS n",
                "RETURN 1 AS v, COLLECT { MATCH (v) RETURN v.name } AS n",
                "WITH 1 AS v, COLLECT { MATCH (v) RETURN v.name } AS n RETURN n",
                "WITH COLLECT { MATCH (v) RETURN v.name } AS n, 1 AS v RETURN n",
                "MATCH (v:Audit) WITH .5 AS x MATCH (v) RETURN v.name AS n",
                "MATCH (v:Audit) WITH DISTINCT .5 AS x MATCH (v) RETURN v.name AS n",
                "MATCH (starts:Audit)-[:SEEN]->(v:Audit) USING JOIN ON starts WITH 1 AS x MATCH (v) "
                        + "RETURN v.name AS n",
                "RETURN {x: COLLECT { MATCH (v) RETURN v.name }} AS n",
                "MATCH (a:Audit) MATCH (v) RETURN v",
                "MATCH (v:Audit) MATCH (v)-[:SEEN]->(b:Audit) RETURN b"))
                .allSatisfy(cypher -> assertThat(apply(cypher, euUsers()).cypher()).as(cypher)
                        .contains("(none(af_rls_label IN labels(v) WHERE"));
        assertThat(apply("MATCH (a)-[:SEEN]->(b:Audit), (a:Audit) RETURN b", euUsers()).appliedPolicyIds())
                .isEmpty();
    }

    @Test
    void namesThatLookLikeClausesDoNotEndTheWhere() {
        assertThat(apply("MATCH (u:User) WHERE u.limit = 5 OR u.name STARTS WITH 'A' RETURN *", euUsers())
                .cypher()).isEqualTo("MATCH (u:User) WHERE ( u.limit = 5 OR u.name STARTS WITH 'A' )"
                        + " AND (u.region = $af_rls_0) RETURN *");
        assertThat(apply("MATCH (u:User) USING INDEX u:User(id) WHERE u.id = 1 RETURN u", euUsers())
                .cypher()).contains("USING INDEX u:User(id) WHERE ( u.id = 1 ) AND (u.region");
        assertThat(apply("MATCH (u:User) USING SCAN u:User RETURN u", euUsers()).cypher())
                .contains("USING SCAN u:User  WHERE (u.region = $af_rls_0) RETURN u");
    }

    // ---- a directive on a relationship type ------------------------------------------------------

    private static final Set<String> RELATIONSHIP_TYPES = Set.of("knows", "seen");

    private Neo4jRowSecurityApplier.Applied applyKnowingTheTypes(String cypher,
                                                                 RowSecurityDirective... directives) {
        return applier.apply(parser.parseStatement(cypher), List.of(directives), () -> RELATIONSHIP_TYPES);
    }

    private RowSecurityDirective recentKnows() {
        return directive("KNOWS", "since", RowSecurityOperator.GREATER_THAN, 2020);
    }

    @Test
    void refusesAStatementThatNamesAPoliciedRelationshipType() {
        assertThat(List.of(
                "MATCH (a:User)-[k:KNOWS]->(b:User) RETURN k.since",
                "MATCH (a:User)-[:KNOWS]->(b:User) RETURN b",
                "MATCH (a:User)-[k:SEEN|KNOWS]->(b) RETURN k",
                "MATCH (a:User) WHERE EXISTS { (a)-[:KNOWS]->(b:User) } RETURN a",
                "MATCH (a:User), (b:User) CREATE (a)-[:KNOWS]->(b)"))
                .allSatisfy(cypher -> assertThatThrownBy(() -> applyKnowingTheTypes(cypher, recentKnows()))
                        .as(cypher).isInstanceOf(UnrewritableRowSecurityException.class)
                        .hasMessageContaining("error.row_security_neo4j_unrewritable"));
    }

    @Test
    void refusesARelationshipPatternThatMayMatchAPoliciedTypeWithoutNamingIt() {
        assertThat(List.of(
                "MATCH (a:User)-[k]->(b:User) RETURN type(k), k.since",
                "MATCH (a:User)-->(b:User) RETURN b",
                "MATCH (a)-[k]->(b) RETURN k",
                "MATCH (a:User)-[*1..2]->(b:User) RETURN b",
                "MATCH (a:User), (b:User) WHERE (a)--(b) RETURN a",
                "MATCH (a:User) RETURN COUNT { (a)-->(b:User) } AS c"))
                .allSatisfy(cypher -> assertThatThrownBy(() -> applyKnowingTheTypes(cypher, recentKnows()))
                        .as(cypher).isInstanceOf(UnrewritableRowSecurityException.class)
                        .hasMessageContaining("error.row_security_neo4j_unrewritable [knows]"));
    }

    @Test
    void aRelationshipTypeIsNeverReportedAsApplied() {
        // The unlabelled node still gets the predicate that guards a label of the same name, but no
        // relationship is filtered by it, so the policy on the type is not listed.
        var applied = applyKnowingTheTypes("MATCH (o:Order)<-[:PLACED]-(u) RETURN u", recentKnows());
        assertThat(applied.cypher()).contains("labels(u)").contains("u.since > $af_rls_1");
        assertThat(applied.appliedPolicyIds()).isEmpty();
        var untouched = applyKnowingTheTypes("MATCH (o:Order)<-[:PLACED]-(u:User) RETURN u", recentKnows());
        assertThat(untouched.cypher()).isEqualTo("MATCH (o:Order)<-[:PLACED]-(u:User) RETURN u");
        assertThat(untouched.appliedPolicyIds()).isEmpty();
    }

    @Test
    void aLabelPolicyStillNarrowsAnUntypedPattern() {
        var applied = applyKnowingTheTypes("MATCH (a:Audit)-->(x) RETURN x", euUsers());
        assertThat(applied.cypher()).contains(UNLESS_USER.formatted("x", "x"));
        assertThat(applied.appliedPolicyIds()).containsExactly(POLICY);
    }

    @Test
    void theRelationshipTypesAreAskedForOnlyWhenTheStatementLeavesSomethingUnnamed() {
        var asked = new int[1];
        applier.apply(parser.parseStatement("MATCH (u:User)-[:SEEN]->(a:Audit) RETURN u"), List.of(euUsers()),
                () -> {
                    asked[0]++;
                    return RELATIONSHIP_TYPES;
                });
        assertThat(asked[0]).isZero();
        applier.apply(parser.parseStatement("MATCH (u:User)-->(a:Audit), (n) RETURN u, n"),
                List.of(euUsers()), () -> {
                    asked[0]++;
                    return RELATIONSHIP_TYPES;
                });
        assertThat(asked[0]).isOne();
    }

    @Test
    void withoutTheTypesOfTheDatabaseADirectiveIsReadAsOneOnALabel() {
        var applied = apply("MATCH (a)-[k]->(b) RETURN k", recentKnows());
        assertThat(applied.appliedPolicyIds()).containsExactly(POLICY);
    }

    // ---- clauses and names the splice has to tell apart --------------------------------------------

    @Test
    void thePredicateGoesBeforeFinishNodetachAndOffset() {
        assertThat(apply("MATCH (u:User) FINISH", euUsers()).cypher())
                .isEqualTo("MATCH (u:User)  WHERE (u.region = $af_rls_0) FINISH");
        assertThat(apply("MATCH (u:User) WHERE u.active FINISH", euUsers()).cypher())
                .isEqualTo("MATCH (u:User) WHERE ( u.active ) AND (u.region = $af_rls_0) FINISH");
        assertThat(apply("MATCH (u:User) NODETACH DELETE u", euUsers()).cypher())
                .isEqualTo("MATCH (u:User)  WHERE (u.region = $af_rls_0) NODETACH DELETE u");
        assertThat(apply("MATCH (u:User) WHERE u.id > 0 OFFSET 1 RETURN u", euUsers()).cypher())
                .isEqualTo("MATCH (u:User) WHERE ( u.id > 0 ) AND (u.region = $af_rls_0) OFFSET 1 RETURN u");
        assertThat(apply("CALL { MATCH (u:User) FINISH }", euUsers()).cypher())
                .isEqualTo("CALL { MATCH (u:User)  WHERE (u.region = $af_rls_0) FINISH }");
        assertThat(apply("MATCH (n) OFFSET (0) RETURN n", euUsers()).cypher())
                .contains("(n)  WHERE ((none(af_rls_label IN labels(n)").contains(") OFFSET (0) RETURN n");
    }

    @Test
    void aKeywordBehindAnOperatorIsAnOperandOfTheCondition() {
        assertThat(apply("MATCH (u:User) WHERE u.age > limit OR u.id = skip RETURN u", euUsers()).cypher())
                .isEqualTo("MATCH (u:User) WHERE ( u.age > limit OR u.id = skip ) AND (u.region = $af_rls_0)"
                        + " RETURN u");
        assertThat(apply("MATCH (u:User) WHERE u.id = u.age - offset RETURN u.finish, finish", euUsers())
                .cypher()).contains("WHERE ( u.id = u.age - offset ) AND (u.region = $af_rls_0) RETURN");
    }

    @Test
    void refusesAConditionWhoseEndWouldBeAGuess() {
        assertRefused("error.row_security_neo4j_unrewritable",
                "MATCH (u:User) WHERE limit < u.age RETURN u",
                "MATCH (u:User) WHERE u.active AND skip RETURN u",
                "MATCH (u:User) WHERE NOT order RETURN u",
                "MATCH (u:User) WHERE u.age > CASE WHEN u.active THEN limit ELSE 0 END RETURN u",
                "MATCH (u:User) WHERE u.id IN set RETURN u");
    }

    // ---- what is not modelled ------------------------------------------------------------------------

    @Test
    void refusesACypher25ClauseUnderAnyDirective() {
        var unrelated = directive("Account", "region", RowSecurityOperator.EQUALS, "EU");
        assertThat(List.of(
                "MATCH (n) FILTER (n:Order) OR true RETURN n",
                "MATCH (n) LET isOrder = (n:Order) RETURN n, isOrder",
                "MATCH (u:User) FILTER WHERE u.active RETURN u",
                "MATCH (u:User) RETURN u NEXT RETURN u.name AS name",
                "MATCH (u:User) FOR x IN [1, 2] RETURN u, x",
                "MATCH (u:User) SEARCH u IN (VECTOR INDEX idx FOR [1.0] LIMIT 3) RETURN u",
                "CALL () { WHEN true THEN RETURN 1 AS x ELSE RETURN 2 AS x } RETURN x",
                "MATCH (o:Order) LET ref = o.ref RETURN ref"))
                .allSatisfy(cypher -> {
                    assertThatThrownBy(() -> apply(cypher, euUsers())).as(cypher)
                            .isInstanceOf(UnrewritableRowSecurityException.class);
                    assertThatThrownBy(() -> apply(cypher, unrelated)).as(cypher)
                            .isInstanceOf(UnrewritableRowSecurityException.class);
                    assertThat(classify(cypher, unrelated).outcome()).as(cypher)
                            .isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
                    assertThat(apply(cypher).cypher()).as(cypher).isEqualTo(cypher);
                });
    }

    @Test
    void namesSpelledLikeCypher25ClausesAreNotRefused() {
        assertThat(List.of(
                "MATCH (u:User) RETURN u.name AS next",
                "MATCH (u:User) WITH u, u.filter AS filter WHERE filter > 1 RETURN u, filter",
                "MATCH (search:User) WHERE search.let = 1 RETURN search.for",
                "MATCH (u:User) WHERE CASE u.region WHEN 'EU' THEN true ELSE false END RETURN u",
                "MATCH (u:User) WHERE CASE WHEN u.id = 1 THEN true END RETURN u"))
                .allSatisfy(cypher -> assertThat(apply(cypher, euUsers()).appliedPolicyIds()).as(cypher)
                        .containsExactly(POLICY));
    }

    @Test
    void refusesAFunctionThatDoesNotShipWithTheServer() {
        var unrelated = directive("Account", "region", RowSecurityOperator.EQUALS, "EU");
        assertThat(List.of(
                "RETURN apoc.map.fromNodes('User', 'name') AS users",
                "UNWIND range(0, 9) AS id RETURN gds.util.asNode(id) AS n",
                "MATCH (a:Audit) RETURN apoc.node.degree(a) AS degree",
                "MATCH (a:Audit) RETURN `apoc`.`node`.`degree`(a) AS degree",
                "RETURN custom.usersOf('EU') AS users"))
                .allSatisfy(cypher -> {
                    assertThatThrownBy(() -> apply(cypher, unrelated)).as(cypher)
                            .isInstanceOf(UnrewritableRowSecurityException.class);
                    assertThat(apply(cypher).cypher()).as(cypher).isEqualTo(cypher);
                });
    }

    @Test
    void leavesTheFunctionsOfTheServerAlone() {
        assertThat(List.of(
                "MATCH (u:User) WHERE u.joined > date.truncate('year', date()) RETURN u",
                "MATCH (u:User) RETURN duration.inDays(u.joined, datetime.realtime()).days AS days",
                "MATCH (u:User) RETURN point.distance(u.home, point({x: 0, y: 0})) AS d",
                "MATCH (u:User) RETURN vector.similarity.cosine(u.embedding, [1.0, 2.0]) AS s",
                "MATCH (u:User) RETURN db.nameFromElementId(elementId(u)) AS db, toUpper(u.name) AS name",
                "CALL db.labels() YIELD label MATCH (u:User) RETURN label, u"))
                .allSatisfy(cypher -> assertThat(apply(cypher, euUsers()).appliedPolicyIds()).as(cypher)
                        .containsExactly(POLICY));
    }
}
