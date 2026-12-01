package com.bablsoft.accessflow.proxy.internal.dryrun;

import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryType;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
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

    // ---- planWithoutBoundValues (#1093) -------------------------------------------------------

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
        final List<String> sql = new java.util.ArrayList<>();
        final List<PreparedStatement> statements = new java.util.ArrayList<>();
        String genericJson = GENERIC_JSON;
        String failingPrefix;
        String failingRestorePrefix;

        Session(int majorVersion) throws SQLException {
            var metaData = mock(java.sql.DatabaseMetaData.class);
            when(metaData.getDatabaseMajorVersion()).thenReturn(majorVersion);
            when(connection.getMetaData()).thenReturn(metaData);
            when(connection.prepareStatement(anyString())).thenAnswer(inv -> {
                String text = inv.getArgument(0);
                sql.add(text);
                var statement = mock(PreparedStatement.class);
                statements.add(statement);
                if ((failingPrefix != null && text.startsWith(failingPrefix))
                        || (failingRestorePrefix != null
                        && text.startsWith(failingRestorePrefix))) {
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
                Set.of(java.util.UUID.randomUUID()), clock.instant(), clock, numberedSql);
    }

    @Test
    void keepsTheBoundFiguresAndTakesPredicateTextFromTheGenericPlan() throws SQLException {
        var session = new Session(18);

        var result = planner.planWithoutBoundValues(
                rowSecuredRequest(session.connection, NUMBERED_SQL));

        assertThat(result.supported()).isTrue();
        assertThat(result.rawPlan()).isNull();
        assertThat(result.estimatedRows()).isEqualTo(10L);
        var root = result.plan();
        assertThat(root.estimatedRows()).isEqualTo(10.0);
        assertThat(root.estimatedCost()).isEqualTo(8.0);
        assertThat(root.detail()).isEqualTo("(o.cid = users.id)");
        assertThat(root.children()).extracting(n -> n.detail())
                .containsExactly("((email)::text = $1)", "(tier = ANY (ARRAY[$2]))");
        assertThat(root.children()).extracting(n -> n.estimatedRows()).containsExactly(1.0, 10.0);
        assertThat(result.toString()).doesNotContain("dana@acme.example");

        var name = session.preparedName();
        assertThat(name).matches("af_dry_run_[0-9a-f]{32}");
        assertThat(session.sql).containsExactly(
                "EXPLAIN (FORMAT JSON) " + BOUND_SQL,
                "SET plan_cache_mode = force_generic_plan",
                "PREPARE " + name + " AS " + NUMBERED_SQL,
                "EXPLAIN (FORMAT JSON) EXECUTE " + name + "(NULL, NULL)",
                "DEALLOCATE " + name,
                "RESET plan_cache_mode");
        // Only the bound EXPLAIN ever receives a value.
        verify(session.statements.getFirst()).setObject(1, "dana@acme.example");
        for (var statement : session.statements.subList(1, session.statements.size())) {
            verify(statement, never()).setObject(anyInt(), any());
            verify(statement).setQueryTimeout(30);
        }
    }

    @Test
    void dropsThePredicateTextWhenTheGenericPlanHasADifferentShape() throws SQLException {
        var session = new Session(18);
        session.genericJson = GENERIC_JSON.replace("Index Scan", "Bitmap Heap Scan");

        var result = planner.planWithoutBoundValues(
                rowSecuredRequest(session.connection, NUMBERED_SQL));

        assertThat(result.plan().detail()).isNull();
        assertThat(result.plan().children()).extracting(n -> n.detail())
                .containsOnlyNulls();
        assertThat(result.rawPlan()).isNull();
        assertThat(result.estimatedRows()).isEqualTo(10L);
        assertThat(session.sql).contains("RESET plan_cache_mode")
                .anyMatch(t -> t.startsWith("DEALLOCATE "));
    }

    @Test
    void dropsThePredicateTextAndOnlyResetsWhenPrepareFails() throws SQLException {
        var session = new Session(18);
        session.failingPrefix = "PREPARE ";

        var result = planner.planWithoutBoundValues(
                rowSecuredRequest(session.connection, NUMBERED_SQL));

        assertThat(result.plan().children()).extracting(n -> n.detail()).containsOnlyNulls();
        assertThat(result.rawPlan()).isNull();
        assertThat(session.sql).noneMatch(t -> t.startsWith("DEALLOCATE "))
                .noneMatch(t -> t.contains(" EXECUTE "))
                .endsWith("RESET plan_cache_mode");
    }

    @Test
    void deallocatesWhenTheGenericExplainFails() throws SQLException {
        var session = new Session(18);
        session.failingPrefix = "EXPLAIN (FORMAT JSON) EXECUTE ";

        var result = planner.planWithoutBoundValues(
                rowSecuredRequest(session.connection, NUMBERED_SQL));

        assertThat(result.plan().detail()).isNull();
        assertThat(session.sql).anyMatch(t -> t.startsWith("DEALLOCATE "))
                .endsWith("RESET plan_cache_mode");
    }

    @Test
    void aFailingSettingTouchesNothingElse() throws SQLException {
        var session = new Session(18);
        session.failingPrefix = "SET plan_cache_mode";

        var result = planner.planWithoutBoundValues(
                rowSecuredRequest(session.connection, NUMBERED_SQL));

        assertThat(result.plan().detail()).isNull();
        assertThat(session.sql).hasSize(2);
    }

    @Test
    void aFailingRestoreStillReturnsThePlaceholderText() throws SQLException {
        var session = new Session(18);
        session.failingRestorePrefix = "DEALLOCATE ";

        var result = planner.planWithoutBoundValues(
                rowSecuredRequest(session.connection, NUMBERED_SQL));

        assertThat(result.plan().children().getFirst().detail())
                .isEqualTo("((email)::text = $1)");
        assertThat(session.sql).endsWith("RESET plan_cache_mode");
    }

    @Test
    void serversBeforeTwelveGetTheTextDroppedWithoutAGenericPlan() throws SQLException {
        var session = new Session(11);

        var result = planner.planWithoutBoundValues(
                rowSecuredRequest(session.connection, NUMBERED_SQL));

        assertThat(result.plan().detail()).isNull();
        assertThat(session.sql).containsExactly("EXPLAIN (FORMAT JSON) " + BOUND_SQL);
    }

    @Test
    void withoutANumberedStatementTheTextIsDropped() throws SQLException {
        var session = new Session(18);

        var result = planner.planWithoutBoundValues(rowSecuredRequest(session.connection, null));

        assertThat(result.plan().detail()).isNull();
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
    void shapeComparisonIsStrict() {
        var leaf = new com.bablsoft.accessflow.core.api.QueryPlanNode("Seq Scan", "t", 1.0, 1.0,
                "(a = 'x')");
        var bound = new com.bablsoft.accessflow.core.api.QueryPlanNode("Limit", null, 1.0, 1.0,
                null, List.of(leaf));

        assertThat(PostgresDryRunPlanner.withGenericDetail(bound, null)).isEmpty();
        assertThat(PostgresDryRunPlanner.withGenericDetail(bound,
                new com.bablsoft.accessflow.core.api.QueryPlanNode("Limit", null, 1.0, 1.0,
                        null))).isEmpty();
        assertThat(PostgresDryRunPlanner.withGenericDetail(bound,
                new com.bablsoft.accessflow.core.api.QueryPlanNode("Limit", null, 1.0, 1.0, null,
                        List.of(new com.bablsoft.accessflow.core.api.QueryPlanNode("Seq Scan",
                                "other", 1.0, 1.0, "(a = $1)"))))).isEmpty();
        assertThat(PostgresDryRunPlanner.withGenericDetail(bound,
                new com.bablsoft.accessflow.core.api.QueryPlanNode("Limit", null, 9.0, 9.0, null,
                        List.of(new com.bablsoft.accessflow.core.api.QueryPlanNode("Seq Scan",
                                "t", 9.0, 9.0, "(a = $1)")))))
                .hasValueSatisfying(tree -> {
                    assertThat(tree.estimatedRows()).isEqualTo(1.0);
                    assertThat(tree.children().getFirst().detail()).isEqualTo("(a = $1)");
                });
    }
}
