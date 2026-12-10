package com.bablsoft.accessflow.proxy.internal.dryrun;

import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryDryRunResult;
import com.bablsoft.accessflow.core.api.QueryPlanNode;
import com.bablsoft.accessflow.core.api.QueryType;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.bablsoft.accessflow.proxy.internal.dryrun.BoundValueRedactor.MARKER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PostgresDryRunPlannerTest {

    private final PostgresDryRunPlanner planner = new PostgresDryRunPlanner(JsonMapper.builder().build());
    private final Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);

    private DryRunPlanRequest request(Connection connection) {
        return new DryRunPlanRequest(connection, "SELECT * FROM users WHERE age > 21",
                List.of(), QueryType.SELECT, "postgresql", java.time.Duration.ofSeconds(30),
                Set.of(), clock.instant(), clock);
    }

    @Test
    void supportsPostgresqlOnly() {
        assertThat(planner.supportedTypes()).containsExactly(DbType.POSTGRESQL);
    }

    @Test
    void parsesJsonPlanTreeAndEstimate() throws SQLException {
        var connection = mock(Connection.class);
        var statement = mock(PreparedStatement.class);
        var rs = mock(ResultSet.class);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true, false);
        when(rs.getString(1)).thenReturn("""
                [ { "Plan": {
                    "Node Type": "Seq Scan",
                    "Relation Name": "users",
                    "Plan Rows": 1000,
                    "Total Cost": 25.5,
                    "Filter": "(age > 21)",
                    "Plans": [ { "Node Type": "Index Scan", "Relation Name": "idx", "Plan Rows": 5 } ]
                } } ]""");

        var result = planner.plan(request(connection));

        assertThat(result.supported()).isTrue();
        assertThat(result.estimatedRows()).isEqualTo(1000L);
        assertThat(result.plan().operation()).isEqualTo("Seq Scan");
        assertThat(result.plan().target()).isEqualTo("users");
        assertThat(result.plan().estimatedCost()).isEqualTo(25.5);
        assertThat(result.plan().detail()).isEqualTo("(age > 21)");
        assertThat(result.plan().children()).hasSize(1);
        assertThat(result.plan().children().getFirst().operation()).isEqualTo("Index Scan");
        assertThat(result.rawPlan()).contains("Seq Scan");
        verify(connection).setReadOnly(true);
    }

    @Test
    void emptyResultSetYieldsSupportedWithNullPlan() throws SQLException {
        var connection = mock(Connection.class);
        var statement = mock(PreparedStatement.class);
        var rs = mock(ResultSet.class);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(false);

        var result = planner.plan(request(connection));

        assertThat(result.supported()).isTrue();
        assertThat(result.plan()).isNull();
        assertThat(result.estimatedRows()).isNull();
    }

    @Test
    void nonJsonPlanFallsBackToRawText() throws SQLException {
        var connection = mock(Connection.class);
        var statement = mock(PreparedStatement.class);
        var rs = mock(ResultSet.class);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true, false);
        when(rs.getString(1)).thenReturn("Seq Scan on users  (cost=0.00..25.50 rows=1000)");

        var result = planner.plan(request(connection));

        assertThat(result.supported()).isTrue();
        assertThat(result.plan()).isNull();
        assertThat(result.rawPlan()).contains("Seq Scan on users");
    }

    // ---- planWithoutBoundValues (#1093, #1094) ----------------------------------------------

    private static final String BOUND_SQL =
            "SELECT * FROM (SELECT * FROM users WHERE email = ? AND tier IN (?)) users";
    private static final String NUMBERED_SQL =
            "SELECT * FROM (SELECT * FROM users WHERE email = $1 AND tier IN ($2)) users";
    private static final String BOUND_JSON = """
            [ { "Plan": { "Node Type": "Nested Loop", "Plan Rows": 10, "Total Cost": 8.0,
                "Join Filter": "(o.cid = users.id)",
                "Plans": [
                  { "Node Type": "Index Scan", "Relation Name": "users", "Plan Rows": 1,
                    "Total Cost": 2.5,
                    "Index Cond": "((email)::text = 'dana@acme.example'::text)" },
                  { "Node Type": "Seq Scan", "Relation Name": "orders", "Plan Rows": 10,
                    "Filter": "(tier = ANY ('{2}'::integer[]))" } ] } } ]""";
    private static final String GENERIC_JSON = """
            [ { "Plan": { "Node Type": "Nested Loop", "Plan Rows": 55, "Total Cost": 90.0,
                "Join Filter": "(o.cid = users.id)",
                "Plans": [
                  { "Node Type": "Index Scan", "Relation Name": "users", "Plan Rows": 5,
                    "Total Cost": 9.5, "Index Cond": "((email)::text = $1)" },
                  { "Node Type": "Seq Scan", "Relation Name": "orders", "Plan Rows": 11,
                    "Filter": "(tier = ANY (ARRAY[$2]))" } ] } } ]""";

    /** A mocked session: records every statement text and answers the EXPLAINs. */
    private static final class Session {
        final Connection connection = mock(Connection.class);
        final List<String> sql = new ArrayList<>();
        final List<PreparedStatement> statements = new ArrayList<>();
        String genericJson = GENERIC_JSON;
        String failingPrefix;

        Session(int majorVersion) throws SQLException {
            var metaData = mock(DatabaseMetaData.class);
            when(metaData.getDatabaseMajorVersion()).thenReturn(majorVersion);
            when(connection.getMetaData()).thenReturn(metaData);
            when(connection.getAutoCommit()).thenReturn(true);
            when(connection.prepareStatement(anyString())).thenAnswer(inv -> {
                String text = inv.getArgument(0);
                sql.add(text);
                var statement = mock(PreparedStatement.class);
                statements.add(statement);
                if (failingPrefix != null && text.startsWith(failingPrefix)) {
                    when(statement.execute()).thenThrow(new SQLException("boom"));
                    when(statement.executeQuery()).thenThrow(new SQLException("boom"));
                    return statement;
                }
                if (text.startsWith("EXPLAIN")) {
                    var rs = mock(ResultSet.class);
                    when(rs.next()).thenReturn(true, false);
                    when(rs.getString(1)).thenReturn(
                            text.contains(" EXECUTE ") ? genericJson : BOUND_JSON);
                    when(statement.executeQuery()).thenReturn(rs);
                }
                return statement;
            });
        }

        String preparedName() {
            return sql.stream().filter(t -> t.startsWith("PREPARE ")).findFirst()
                    .map(t -> t.substring("PREPARE ".length(), t.indexOf(" AS ")))
                    .orElseThrow();
        }
    }

    private DryRunPlanRequest rowSecuredRequest(Connection connection, String numberedSql) {
        return new DryRunPlanRequest(connection, BOUND_SQL, List.of("dana@acme.example", 2),
                QueryType.SELECT, "postgresql", java.time.Duration.ofSeconds(30),
                Set.of(UUID.randomUUID()), clock.instant(), clock, numberedSql);
    }

    private QueryDryRunResult planRowSecured(Session session) throws SQLException {
        return planner.planWithoutBoundValues(rowSecuredRequest(session.connection, NUMBERED_SQL));
    }

    /** The bound plan's own text with each value masked (#1094): the generic plan is unused. */
    private static void assertBoundTextMasked(QueryDryRunResult result) {
        assertThat(result.plan().detail()).isEqualTo("(o.cid = users.id)");
        assertThat(result.plan().children()).extracting(QueryPlanNode::detail).containsExactly(
                "((email)::text = '" + MARKER + "'::text)",
                "(tier = ANY ('{" + MARKER + "}'::integer[]))");
        assertRawPlanMasked(result);
        assertThat(result.estimatedRows()).isEqualTo(10L);
    }

    private static void assertRawPlanMasked(QueryDryRunResult result) {
        assertThat(result.rawPlan())
                .contains("\"Index Cond\": \"((email)::text = '" + MARKER + "'::text)\"")
                .contains("\"Plan Rows\": 10")
                .doesNotContain("dana").doesNotContain("acme");
        assertThat(result.toString()).doesNotContain("dana@acme.example");
    }

    @Test
    void keepsTheBoundFiguresAndTakesPredicateTextFromTheGenericPlan() throws SQLException {
        var session = new Session(18);

        var result = planRowSecured(session);

        assertThat(result.supported()).isTrue();
        // The raw plan is the bound one with each value masked; the generic one's figures differ.
        assertRawPlanMasked(result);
        assertThat(result.estimatedRows()).isEqualTo(10L);
        var root = result.plan();
        assertThat(root.estimatedRows()).isEqualTo(10.0);
        assertThat(root.estimatedCost()).isEqualTo(8.0);
        assertThat(root.detail()).isEqualTo("(o.cid = users.id)");
        assertThat(root.children()).extracting(QueryPlanNode::detail)
                .containsExactly("((email)::text = $1)", "(tier = ANY (ARRAY[$2]))");
        assertThat(root.children()).extracting(QueryPlanNode::estimatedRows)
                .containsExactly(1.0, 10.0);
        assertThat(result.toString()).doesNotContain("dana@acme.example");

        var name = session.preparedName();
        assertThat(name).matches("af_dry_run_[0-9a-f]{32}");
        assertThat(session.sql).containsExactly(
                "EXPLAIN (FORMAT JSON) " + BOUND_SQL,
                "SET LOCAL plan_cache_mode = force_generic_plan",
                "PREPARE " + name + " AS " + NUMBERED_SQL,
                "EXPLAIN (FORMAT JSON) EXECUTE " + name + "(NULL, NULL)",
                "DEALLOCATE " + name);
        // Only the bound EXPLAIN ever receives a value.
        verify(session.statements.getFirst()).setObject(1, "dana@acme.example");
        for (var statement : session.statements.subList(1, session.statements.size())) {
            verify(statement, never()).setObject(anyInt(), any());
            verify(statement).setQueryTimeout(30);
        }
        // The generic steps share one transaction that is rolled back, ending SET LOCAL.
        var order = inOrder(session.connection);
        order.verify(session.connection).setAutoCommit(false);
        order.verify(session.connection).prepareStatement(startsWith("SET LOCAL"));
        order.verify(session.connection).prepareStatement(startsWith("DEALLOCATE "));
        order.verify(session.connection).rollback();
        order.verify(session.connection).setAutoCommit(true);
    }

    @Test
    void masksTheBoundTextWhenTheGenericPlanTakesAnotherNodeType() throws SQLException {
        var session = new Session(18);
        session.genericJson = GENERIC_JSON.replace("Index Scan", "Bitmap Heap Scan");

        assertBoundTextMasked(planRowSecured(session));
        assertThat(session.sql).anyMatch(t -> t.startsWith("DEALLOCATE "));
        verify(session.connection).rollback();
    }

    @Test
    void masksTheBoundTextWhenTheGenericPlanUsesAnotherIndex() throws SQLException {
        var session = new Session(18);
        session.genericJson = GENERIC_JSON.replace("\"Relation Name\": \"users\", \"Plan Rows\": 5",
                "\"Relation Name\": \"users\", \"Index Name\": \"users_tier\", \"Plan Rows\": 5");

        assertBoundTextMasked(planRowSecured(session));
    }

    @Test
    void masksTheBoundTextWhenTheGenericPlanFiltersInsteadOfUsingTheIndex()
            throws SQLException {
        var session = new Session(18);
        session.genericJson = GENERIC_JSON.replace("\"Index Cond\"", "\"Filter\"");

        assertBoundTextMasked(planRowSecured(session));
    }

    @Test
    void aFailingPrepareRollsBackWithoutDeallocating() throws SQLException {
        var session = new Session(18);
        session.failingPrefix = "PREPARE ";

        assertBoundTextMasked(planRowSecured(session));
        assertThat(session.sql).noneMatch(t -> t.startsWith("DEALLOCATE "))
                .noneMatch(t -> t.contains(" EXECUTE "));
        verify(session.connection).rollback();
        verify(session.connection).setAutoCommit(true);
    }

    @Test
    void aFailingGenericExplainDeallocatesAfterTheRollback() throws SQLException {
        var session = new Session(18);
        session.failingPrefix = "EXPLAIN (FORMAT JSON) EXECUTE ";

        assertBoundTextMasked(planRowSecured(session));
        var order = inOrder(session.connection);
        order.verify(session.connection).rollback();
        order.verify(session.connection).setAutoCommit(true);
        order.verify(session.connection).prepareStatement(startsWith("DEALLOCATE "));
    }

    @Test
    void aFailingSettingTouchesNothingElse() throws SQLException {
        var session = new Session(18);
        session.failingPrefix = "SET LOCAL";

        assertBoundTextMasked(planRowSecured(session));
        assertThat(session.sql).hasSize(2);
        verify(session.connection).rollback();
    }

    @Test
    void aFailingDeallocateMasksTheBoundTextAndRetriesOutsideTheTransaction() throws SQLException {
        var session = new Session(18);
        session.failingPrefix = "DEALLOCATE ";

        assertBoundTextMasked(planRowSecured(session));
        assertThat(session.sql).filteredOn(t -> t.startsWith("DEALLOCATE ")).hasSize(2);
    }

    @Test
    void aFailingRollbackStillReturnsThePlaceholderText() throws SQLException {
        var session = new Session(18);
        doThrow(new SQLException("gone")).when(session.connection).rollback();
        doThrow(new SQLException("gone")).when(session.connection).setAutoCommit(true);

        var result = planRowSecured(session);

        assertThat(result.plan().children().getFirst().detail())
                .isEqualTo("((email)::text = $1)");
    }

    @Test
    void serversBeforeTwelveGetTheBoundTextMaskedWithoutAGenericPlan() throws SQLException {
        var session = new Session(11);

        assertBoundTextMasked(planRowSecured(session));
        assertThat(session.sql).containsExactly("EXPLAIN (FORMAT JSON) " + BOUND_SQL);
        verify(session.connection, never()).setAutoCommit(anyBoolean());
    }

    @Test
    void withoutANumberedStatementTheBoundTextIsMasked() throws SQLException {
        var session = new Session(18);

        assertBoundTextMasked(planner.planWithoutBoundValues(
                rowSecuredRequest(session.connection, null)));
        assertThat(session.sql).hasSize(1);
    }

    @Test
    void anEmptyBoundPlanIsReturnedAsIs() throws SQLException {
        var connection = mock(Connection.class);
        var statement = mock(PreparedStatement.class);
        var rs = mock(ResultSet.class);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(false);

        var result = planner.planWithoutBoundValues(rowSecuredRequest(connection, NUMBERED_SQL));

        assertThat(result.supported()).isTrue();
        assertThat(result.plan()).isNull();
        verify(connection).prepareStatement(anyString());
    }

    @Test
    void sameShapeComparesTypeRelationIndexAndConditionKindAtEveryNode() {
        var mapper = JsonMapper.builder().build();
        var bound = mapper.readTree(BOUND_JSON).get(0).get("Plan");

        assertThat(PostgresDryRunPlanner.sameShape(bound,
                mapper.readTree(GENERIC_JSON).get(0).get("Plan"))).isTrue();
        assertThat(PostgresDryRunPlanner.sameShape(bound, null)).isFalse();
        assertThat(PostgresDryRunPlanner.sameShape(null, bound)).isFalse();
        assertThat(PostgresDryRunPlanner.sameShape(bound, mapper.readTree(GENERIC_JSON
                .replace("\"Relation Name\": \"orders\"", "\"Relation Name\": \"other\""))
                .get(0).get("Plan"))).isFalse();
        assertThat(PostgresDryRunPlanner.sameShape(bound, mapper.readTree("""
                { "Node Type": "Nested Loop", "Join Filter": "(o.cid = users.id)",
                  "Plans": [ { "Node Type": "Index Scan", "Relation Name": "users",
                               "Index Cond": "((email)::text = $1)" } ] }"""))).isFalse();
    }

    @Test
    void shapeComparisonIsStrict() {
        var leaf = new QueryPlanNode("Seq Scan", "t", 1.0, 1.0, "(a = 'x')");
        var bound = new QueryPlanNode("Limit", null, 1.0, 1.0, null, List.of(leaf));

        assertThat(PostgresDryRunPlanner.withGenericDetail(bound, null)).isEmpty();
        assertThat(PostgresDryRunPlanner.withGenericDetail(bound,
                new QueryPlanNode("Limit", null, 1.0, 1.0, null))).isEmpty();
        assertThat(PostgresDryRunPlanner.withGenericDetail(bound,
                new QueryPlanNode("Limit", null, 1.0, 1.0, null,
                        List.of(new QueryPlanNode("Seq Scan", "other", 1.0, 1.0, "(a = $1)")))))
                .isEmpty();
        assertThat(PostgresDryRunPlanner.withGenericDetail(bound,
                new QueryPlanNode("Limit", null, 9.0, 9.0, null,
                        List.of(new QueryPlanNode("Seq Scan", "t", 9.0, 9.0, "(a = $1)")))))
                .hasValueSatisfying(tree -> {
                    assertThat(tree.estimatedRows()).isEqualTo(1.0);
                    assertThat(tree.children().getFirst().detail()).isEqualTo("(a = $1)");
                });
    }

    @Test
    void keepsStructuralFieldsAsAttributesAndLeavesExpressionTextOut() throws SQLException {
        var connection = mock(Connection.class);
        var statement = mock(PreparedStatement.class);
        var rs = mock(ResultSet.class);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true, false);
        when(rs.getString(1)).thenReturn("""
                [ { "Plan": {
                    "Node Type": "Index Scan", "Parallel Aware": false,
                    "Scan Direction": "Forward", "Index Name": "users_email_idx",
                    "Relation Name": "users", "Schema": "public", "Alias": "u",
                    "Startup Cost": 0.29, "Total Cost": 8.3, "Plan Rows": 1, "Plan Width": 72,
                    "Index Cond": "(email = 'dana@acme.example'::text)",
                    "Sort Key": ["(lower(email) = 'x')"], "Output": ["id", "email"]
                } } ]""");

        var node = planner.plan(request(connection)).plan();

        assertThat(node.attributes()).containsExactly(
                java.util.Map.entry("Schema", "public"),
                java.util.Map.entry("Alias", "u"),
                java.util.Map.entry("Index Name", "users_email_idx"),
                java.util.Map.entry("Scan Direction", "Forward"),
                java.util.Map.entry("Startup Cost", "0.29"),
                java.util.Map.entry("Plan Width", "72"),
                java.util.Map.entry("Parallel Aware", "false"));
        assertThat(node.detail()).contains("dana@acme.example");
    }
}
