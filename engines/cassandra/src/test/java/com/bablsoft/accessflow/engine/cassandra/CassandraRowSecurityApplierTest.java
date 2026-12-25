package com.bablsoft.accessflow.engine.cassandra;

import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.RowSecurityOutcome;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CassandraRowSecurityApplierTest {

    private static final UUID POLICY = UUID.randomUUID();
    private static final Set<String> KEY_COLUMNS = Set.of("tenant_id");

    private final CqlQueryParser parser = new CqlQueryParser(TestMessages.keyEcho());
    private final CassandraRowSecurityApplier applier =
            new CassandraRowSecurityApplier(TestMessages.keyEcho());

    private RowSecurityDirective directive(String table, String column, RowSecurityOperator op,
                                           List<Object> values) {
        return new RowSecurityDirective(POLICY, table, column, op, values);
    }

    @Test
    void noMatchingDirectiveIsNoOp() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        var applied = applier.apply(statement,
                List.of(directive("orders", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))),
                KEY_COLUMNS);
        assertThat(applied.cql()).isEqualTo(statement.sql());
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.appliedPolicyIds()).isEmpty();
    }

    @Test
    void splicesKeyColumnEqualsIntoExistingWhere() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        var applied = applier.apply(statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))),
                KEY_COLUMNS);
        assertThat(applied.cql())
                .contains("WHERE id = 1 AND \"tenant_id\" = :af_rls_0");
        assertThat(applied.parameters()).containsEntry("af_rls_0", 7);
        assertThat(applied.appliedPolicyIds()).containsExactly(POLICY);
    }

    // ---- a relation the statement already carries ------------------------------------------------

    private CassandraRowSecurityApplier.Applied applyHeld(String cql, RowSecurityOperator op,
                                                          Object... values) {
        return applier.apply(parser.parseStatement(cql),
                List.of(directive("users", "tenant_id", op, List.of(values))), KEY_COLUMNS);
    }

    /**
     * CQL takes one relation per column once an equality is involved, and an UPDATE or DELETE has
     * to name its whole primary key — so a second relation on the policy column made the server
     * refuse every such write. The statement's own relation is the policy here.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "SELECT * FROM users WHERE tenant_id = 7",
            "SELECT * FROM users WHERE tenant_id = 7 AND id = 1 LIMIT 5",
            "SELECT * FROM users WHERE id = 1 AND tenant_id = 7 ALLOW FILTERING",
            "UPDATE users SET name = 'x' WHERE tenant_id = 7 AND id = 1",
            "UPDATE users USING TTL 60 SET name = 'x' WHERE tenant_id = 7 AND id = 1 IF EXISTS",
            "DELETE FROM users WHERE tenant_id = 7 AND id = 1",
            "DELETE FROM users WHERE \"tenant_id\" = 7 AND id = 1",
            "DELETE FROM users WHERE TENANT_ID = 7 AND id = 1",
            "SELECT * FROM users WHERE tenant_id IN (7)",
            "SELECT * FROM users WHERE tenant_id = '7'",
            "SELECT * FROM users WHERE tenant_id = $$7$$"
    })
    void aStatementThatAlreadyRestrictsThePolicyColumnToItsValueIsLeftAsItIs(String cql) {
        var applied = applyHeld(cql, RowSecurityOperator.EQUALS, 7);

        assertThat(applied.cql()).isEqualTo(cql);
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.appliedPolicyIds()).containsExactly(POLICY);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "DELETE FROM users WHERE tenant_id = 7 AND id = 1",
            "DELETE FROM users WHERE tenant_id IN (7, 9) AND id = 1",
            "SELECT * FROM users WHERE tenant_id IN (9)"
    })
    void anInPolicyIsHeldByValuesInsideIt(String cql) {
        var applied = applyHeld(cql, RowSecurityOperator.IN, 7, 9);

        assertThat(applied.cql()).isEqualTo(cql);
        assertThat(applied.appliedPolicyIds()).containsExactly(POLICY);
    }

    /** The statement names rows the policy excludes. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "SELECT * FROM users WHERE tenant_id = 8",
            "DELETE FROM users WHERE tenant_id = 8 AND id = 1",
            "UPDATE users SET name = 'x' WHERE tenant_id IN (7, 8) AND id = 1",
            "SELECT * FROM users WHERE tenant_id = '07'",
            "SELECT * FROM users WHERE tenant_id = 7.0"
    })
    void aStatementThatNamesAValueOutsideThePolicyIsRefused(String cql) {
        assertThatThrownBy(() -> applyHeld(cql, RowSecurityOperator.EQUALS, 7))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageStartingWith("error.row_security_cassandra_unrewritable");
    }

    /** Anything but = or IN over literals is still given the policy relation, as before. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "SELECT * FROM users WHERE tenant_id > 3",
            "SELECT * FROM users WHERE tenant_id = toInt(7)",
            "SELECT * FROM users WHERE tenant_id IN (7, toInt(8))",
            "SELECT * FROM users WHERE tenant_id IN ()",
            "SELECT * FROM users WHERE (tenant_id, id) = (7, 1)",
            "SELECT * FROM users WHERE tenant_id = 7 AND tenant_id = 7",
            "SELECT * FROM users WHERE id = 1"
    })
    void anyOtherRelationOnThePolicyColumnStillGetsThePolicyAppended(String cql) {
        var applied = applyHeld(cql, RowSecurityOperator.EQUALS, 7);

        assertThat(applied.cql()).contains("AND \"tenant_id\" = :af_rls_0");
        assertThat(applied.parameters()).containsEntry("af_rls_0", 7);
    }

    @Test
    void aRangePolicyIsNeverTakenAsHeld() {
        var applied = applyHeld("SELECT * FROM users WHERE tenant_id = 7",
                RowSecurityOperator.LESS_THAN, 10);

        assertThat(applied.cql()).contains("AND \"tenant_id\" < :af_rls_0");
    }

    @Test
    void aPolicyThatIsHeldAndOneThatIsNotAreAppliedTogether() {
        var second = new RowSecurityDirective(UUID.randomUUID(), "users", "region",
                RowSecurityOperator.EQUALS, List.of("eu"));
        var applied = applier.apply(
                parser.parseStatement("SELECT * FROM users WHERE tenant_id = 7"),
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7)),
                        second), Set.of("tenant_id", "region"));

        assertThat(applied.cql()).isEqualTo(
                "SELECT * FROM users WHERE tenant_id = 7 AND \"region\" = :af_rls_0 ");
        assertThat(applied.parameters()).containsOnly(Map.entry("af_rls_0", "eu"));
        assertThat(applied.appliedPolicyIds()).containsExactlyInAnyOrder(POLICY, second.policyId());
    }

    @Test
    void addsWhereWhenAbsent() {
        var statement = parser.parseStatement("SELECT * FROM users");
        var applied = applier.apply(statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))),
                KEY_COLUMNS);
        assertThat(applied.cql()).contains("WHERE \"tenant_id\" = :af_rls_0");
    }

    @Test
    void splicesBeforeLimitTail() {
        var statement = parser.parseStatement("SELECT * FROM users LIMIT 10");
        var applied = applier.apply(statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))),
                KEY_COLUMNS);
        assertThat(applied.cql()).contains("WHERE \"tenant_id\" = :af_rls_0").contains("LIMIT 10");
        assertThat(applied.cql().indexOf("WHERE")).isLessThan(applied.cql().indexOf("LIMIT"));
    }

    @Test
    void bindsInOperatorAsList() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        var applied = applier.apply(statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.IN, List.of(1, 2))),
                KEY_COLUMNS);
        assertThat(applied.cql()).contains("\"tenant_id\" IN :af_rls_0");
        assertThat(applied.parameters()).containsEntry("af_rls_0", List.of(1, 2));
    }

    @Test
    void failsClosedOnNonKeyColumn() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        assertThatThrownBy(() -> applier.apply(statement,
                List.of(directive("users", "email", RowSecurityOperator.EQUALS, List.of("a"))),
                KEY_COLUMNS))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_cassandra_unrewritable");
    }

    @Test
    void failsClosedOnUnsupportedOperators() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        assertThatThrownBy(() -> applier.apply(statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.NOT_EQUALS, List.of(7))),
                KEY_COLUMNS)).isInstanceOf(UnrewritableRowSecurityException.class);
        assertThatThrownBy(() -> applier.apply(statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.NOT_IN, List.of(7))),
                KEY_COLUMNS)).isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void failsClosedOnEmptyValues() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        assertThatThrownBy(() -> applier.apply(statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of())),
                KEY_COLUMNS)).isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void rejectsInsertIntoPolicedTable() {
        var statement = parser.parseStatement("INSERT INTO users (id) VALUES (1)");
        assertThatThrownBy(() -> applier.apply(statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))),
                KEY_COLUMNS))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_cassandra_insert_unsupported");
    }

    @Test
    void splicesUpdateAndDeleteOnKeyColumn() {
        var update = parser.parseStatement("UPDATE users SET name = 'a' WHERE id = 1");
        assertThat(applier.apply(update,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))),
                KEY_COLUMNS).cql()).contains("\"tenant_id\" = :af_rls_0");
        var delete = parser.parseStatement("DELETE FROM users WHERE id = 1");
        assertThat(applier.apply(delete,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))),
                KEY_COLUMNS).cql()).contains("\"tenant_id\" = :af_rls_0");
    }

    @Test
    void ddlIsUnaffected() {
        var statement = parser.parseStatement("TRUNCATE users");
        var applied = applier.apply(statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))),
                KEY_COLUMNS);
        assertThat(applied.cql()).isEqualTo(statement.sql());
        assertThat(applied.parameters()).isEmpty();
    }

    // ---- offline classification (AF-630) --------------------------------------------------------
    //
    // Cassandra is the one engine that cannot always answer offline: splicing succeeds only when the
    // directive's column is a partition or clustering key, and the key set comes from a live
    // CqlSession. classify() therefore reports only what holds for ANY key set, and returns UNKNOWN
    // — never NOT_APPLICABLE — for the rest.

    private static final String ENGINE = "cassandra";

    @Test
    void classifyReportsNotApplicableWhenNoDirectiveTargetsTheTable() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        var result = applier.classify(ENGINE, statement,
                List.of(directive("orders", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
        assertThat(result.engineId()).isEqualTo(ENGINE);
    }

    @Test
    void classifyReportsNotApplicableForNoDirectivesAtAll() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        assertThat(applier.classify(ENGINE, statement, List.of()).outcome())
                .isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
    }

    @Test
    void classifyReportsNotApplicableForDdlEvenOnAPoliciedTable() {
        var statement = parser.parseStatement("CREATE TABLE users (id int PRIMARY KEY)");
        var result = applier.classify(ENGINE, statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
    }

    @Test
    void classifyReportsFailClosedForAnInsertIntoAPoliciedTable() {
        var statement = parser.parseStatement("INSERT INTO users (id) VALUES (1)");
        var result = applier.classify(ENGINE, statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason()).contains("error.row_security_cassandra_insert_unsupported");
    }

    @Test
    void classifyReportsFailClosedForADenyAllDirectiveWhateverTheKeys() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        var result = applier.classify(ENGINE, statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.IN, List.of())));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason()).contains("error.row_security_cassandra_unrewritable");
    }

    @Test
    void classifyReportsFailClosedForOperatorsCqlCannotFilter() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        for (var operator : List.of(RowSecurityOperator.NOT_EQUALS, RowSecurityOperator.NOT_IN,
                RowSecurityOperator.IS_NULL)) {
            var result = applier.classify(ENGINE, statement,
                    List.of(directive("users", "tenant_id", operator, List.of(7))));
            assertThat(result.outcome())
                    .as("operator %s", operator)
                    .isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        }
    }

    @Test
    void classifyReportsUnknownWhenTheAnswerDependsOnTheKeyColumns() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        var result = applier.classify(ENGINE, statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))));
        // Whether tenant_id is a key column is only knowable from a live session, so the honest
        // answer is UNKNOWN — never NOT_APPLICABLE, which the simulator would read as "no impact".
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.UNKNOWN);
        assertThat(result.reason()).contains("error.row_security_cassandra_keys_unknown");
        assertThat(result.appliedPolicyIds()).isEmpty();
    }

    @Test
    void classifyIsConsistentWithApplyOnTheProvableBranches() {
        var statement = parser.parseStatement("INSERT INTO users (id) VALUES (1)");
        var directives = List.of(
                directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7)));
        assertThat(applier.classify(ENGINE, statement, directives).outcome())
                .isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThatThrownBy(() -> applier.apply(statement, directives, KEY_COLUMNS))
                .isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void classifyStampsTheCallerSuppliedEngineIdSoScyllaDbReportsItsOwn() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        var result = applier.classify("scylladb", statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))));
        assertThat(result.engineId()).isEqualTo("scylladb");
    }

    /**
     * A line comment runs to the end of its line. Appending the predicate to a line that ends in
     * one would comment the policy out, so the line break the splice trims off has to go back.
     */
    @Test
    void aLineCommentBeforeTheSplicePointDoesNotCommentThePolicyOut() {
        var policy = List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7)));

        var added = applier.apply(parser.parseStatement(
                "SELECT * FROM users -- everyone\nLIMIT 10"), policy, KEY_COLUMNS);
        var extended = applier.apply(parser.parseStatement(
                "SELECT * FROM users WHERE id = 1 // one row\nLIMIT 10"), policy, KEY_COLUMNS);

        assertThat(added.cql()).isEqualTo(
                "SELECT * FROM users -- everyone\nWHERE \"tenant_id\" = :af_rls_0 LIMIT 10");
        assertThat(extended.cql()).isEqualTo("SELECT * FROM users "
                + "WHERE id = 1 // one row\n AND \"tenant_id\" = :af_rls_0 LIMIT 10");
    }

    // ---- shape of the rewrite --------------------------------------------------------------------

    private List<RowSecurityDirective> tenantPolicy() {
        return List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7)));
    }

    private String rewrite(String cql) {
        return applier.apply(parser.parseStatement(cql), tenantPolicy(), KEY_COLUMNS).cql();
    }

    private void assertRefused(String cql) {
        var statement = parser.parseStatement(cql);
        assertThatThrownBy(() -> applier.apply(statement, tenantPolicy(), KEY_COLUMNS)).as(cql)
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_cassandra_unrewritable");
        assertThat(applier.classify(ENGINE, statement, tenantPolicy()).outcome()).as(cql)
                .isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
    }

    /**
     * A CQL condition is relations joined by AND, and the server rejects a parenthesised group of
     * them — so every policy relation is appended bare.
     */
    @Test
    void joinsPolicyRelationsToTheSubmittedOnesWithAndAndNoParentheses() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id > 1 AND id < 9 LIMIT 5");
        var applied = applier.apply(statement, List.of(
                directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7)),
                directive("users", "id", RowSecurityOperator.LESS_THAN, List.of(100))),
                Set.of("tenant_id", "id"));
        assertThat(applied.cql()).isEqualTo("SELECT * FROM users WHERE id > 1 AND id < 9 "
                + "AND \"tenant_id\" = :af_rls_0 AND \"id\" < :af_rls_1 LIMIT 5");
    }

    @Test
    void aClauseKeywordIsABoundaryOnlyWhereItOpensAClause() {
        // GROUP and PER are not reserved: on their own they are column names.
        assertThat(rewrite("SELECT group FROM users"))
                .isEqualTo("SELECT group FROM users WHERE \"tenant_id\" = :af_rls_0 ");
        assertThat(rewrite("SELECT * FROM users WHERE per = 1 PER PARTITION LIMIT 2")).isEqualTo(
                "SELECT * FROM users WHERE per = 1 AND \"tenant_id\" = :af_rls_0 "
                        + "PER PARTITION LIMIT 2");
        assertThat(rewrite("SELECT * FROM users WHERE id = 1 GROUP BY tenant_id ALLOW FILTERING"))
                .isEqualTo("SELECT * FROM users WHERE id = 1 AND \"tenant_id\" = :af_rls_0 "
                        + "GROUP BY tenant_id ALLOW FILTERING");
        assertRefused("SELECT * FROM users ALLOW");
        assertRefused("SELECT * FROM users WHERE id = 1 ORDER id");
    }

    @Test
    void scyllaTrailingClausesStayBehindThePredicate() {
        assertThat(rewrite("SELECT * FROM users BYPASS CACHE"))
                .isEqualTo("SELECT * FROM users WHERE \"tenant_id\" = :af_rls_0 BYPASS CACHE");
        assertThat(rewrite("SELECT * FROM users WHERE id = 1 USING TIMEOUT 5s")).isEqualTo(
                "SELECT * FROM users WHERE id = 1 AND \"tenant_id\" = :af_rls_0 USING TIMEOUT 5s");
        // UPDATE and DELETE carry USING in front of WHERE, where it is no boundary.
        assertThat(rewrite("DELETE FROM users USING TIMESTAMP 1")).isEqualTo(
                "DELETE FROM users USING TIMESTAMP 1 WHERE \"tenant_id\" = :af_rls_0 ");
        assertRefused("UPDATE users SET name = 'x' WHERE id = 1 USING TTL 5");
        assertRefused("SELECT * FROM users USING TTL 5");
    }

    @Test
    void refusesAConditionItCannotAppendTo() {
        assertRefused("SELECT * FROM users WHERE id = 1 OR id = 2");
        assertRefused("SELECT * FROM users WHERE id = 1 WHERE id = 2");
        assertRefused("SELECT * FROM users WHERE LIMIT 1");
    }

    /** The splice constrains the target reference only, so no other mention may slip by. */
    @Test
    void refusesAPoliciedTableNamedAnywhereButAsTheTarget() {
        assertRefused("SELECT * FROM events WHERE id IN (SELECT id FROM users)");
        assertRefused("SELECT * FROM users WHERE id IN (SELECT id FROM app.\"Users\")");
        assertRefused("SELECT name AS users FROM users");
        assertRefused("SELECT users FROM events");
        // A qualifier is not a reference: keyspace `users`, table `events`.
        var qualifier = parser.parseStatement("SELECT * FROM users.events");
        assertThat(applier.apply(qualifier, tenantPolicy(), KEY_COLUMNS).appliedPolicyIds())
                .isEmpty();
        assertThat(applier.classify(ENGINE, qualifier, tenantPolicy()).outcome())
                .isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
    }

    @Test
    void refusesDdlThatReadsRowsOfAPoliciedTableAndLetsPlainDdlPass() {
        assertRefused("CREATE MATERIALIZED VIEW by_name AS SELECT * FROM users "
                + "WHERE name IS NOT NULL PRIMARY KEY (name, tenant_id, id)");
        for (var ddl : new String[] {"TRUNCATE users", "DROP TABLE users",
                "CREATE INDEX users_email ON users (email)", "ALTER TABLE users ADD nick text"}) {
            var statement = parser.parseStatement(ddl);
            assertThat(applier.apply(statement, tenantPolicy(), KEY_COLUMNS).cql()).isEqualTo(ddl);
            assertThat(applier.classify(ENGINE, statement, tenantPolicy()).outcome())
                    .isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
        }
    }
}
