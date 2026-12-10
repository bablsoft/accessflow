package com.bablsoft.accessflow.proxy.internal.dryrun;

import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryType;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static com.bablsoft.accessflow.proxy.internal.dryrun.BoundValueRedactor.MARKER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MySqlDryRunPlannerTest {

    private final MySqlDryRunPlanner planner = new MySqlDryRunPlanner(JsonMapper.builder().build());
    private final Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);

    private DryRunPlanRequest request(Connection connection) {
        return new DryRunPlanRequest(connection, "SELECT * FROM users", List.of(), QueryType.SELECT,
                "mysql", Duration.ofSeconds(30), Set.of(), clock.instant(), clock);
    }

    private DryRunPlanRequest rowSecuredRequest(Connection connection, List<Object> binds) {
        return new DryRunPlanRequest(connection, "SELECT * FROM (SELECT * FROM users WHERE email = ?)"
                + " users", binds, QueryType.SELECT, "mysql", Duration.ofSeconds(30), Set.of(),
                clock.instant(), clock);
    }

    /** A connection whose JSON EXPLAIN answers {@code json} and whose tabular EXPLAIN fails. */
    private static Connection answering(String json) throws SQLException {
        var connection = mock(Connection.class);
        var statement = mock(PreparedStatement.class);
        var rs = mock(ResultSet.class);
        doThrow(new SQLException("tabular EXPLAIN refused"))
                .when(connection).prepareStatement(anyString());
        doReturn(statement).when(connection).prepareStatement(startsWith("EXPLAIN FORMAT=JSON"));
        when(statement.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true, false);
        when(rs.getString(1)).thenReturn(json);
        return connection;
    }

    private static void answerTabular(Connection connection, List<String> columns,
                                      List<List<String>> rows) throws SQLException {
        answerTabular(connection, "EXPLAIN", columns, rows);
    }

    private static void answerTabular(Connection connection, String explain, List<String> columns,
                                      List<List<String>> rows) throws SQLException {
        var statement = mock(PreparedStatement.class);
        var rs = mock(ResultSet.class);
        var meta = mock(ResultSetMetaData.class);
        doReturn(statement).when(connection).prepareStatement(explain + " SELECT * FROM users");
        when(statement.executeQuery()).thenReturn(rs);
        when(rs.getMetaData()).thenReturn(meta);
        when(meta.getColumnCount()).thenReturn(columns.size());
        for (int i = 0; i < columns.size(); i++) {
            when(meta.getColumnLabel(i + 1)).thenReturn(columns.get(i));
        }
        var cursor = new int[] {-1};
        when(rs.next()).thenAnswer(inv -> ++cursor[0] < rows.size());
        when(rs.getString(anyInt())).thenAnswer(
                inv -> rows.get(cursor[0]).get(inv.<Integer>getArgument(0) - 1));
    }

    @Test
    void planWithoutBoundValuesMasksTheValuesConnectorJInlined() throws SQLException {
        // MySQL / MariaDB have no generic-plan EXPLAIN (#1093) and Connector/J substitutes the binds
        // client-side, so the value is masked in the text it was inlined into (#1094).
        var connection = answering("""
                { "query_block": { "select_id": 1,
                    "table": { "table_name": "users", "access_type": "ref",
                        "rows_produced_per_join": 1,
                        "attached_condition": "(`db`.`users`.`email` = 'o\\\\'brien@acme.example')" }
                } }""");

        var result = planner.planWithoutBoundValues(
                rowSecuredRequest(connection, List.of("o'brien@acme.example")));

        var table = result.plan().children().getFirst();
        assertThat(table.detail()).isEqualTo("(`db`.`users`.`email` = '" + MARKER + "')");
        assertThat(table.target()).isEqualTo("users");
        assertThat(table.estimatedRows()).isEqualTo(1.0);
        assertThat(result.rawPlan()).contains("\"attached_condition\": \"(`db`.`users`.`email` = '"
                + MARKER + "')\"");
        assertThat(result.toString()).doesNotContain("brien");
    }

    @Test
    void planWithoutBoundValuesDropsATemporalLiteralTheValueWasConvertedInto() throws SQLException {
        var connection = answering("""
                { "query_block": { "select_id": 1,
                    "table": { "table_name": "users", "access_type": "ALL",
                        "rows_produced_per_join": 4,
                        "attached_condition": "(`db`.`users`.`joined` = DATE'2024-01-01')" }
                } }""");

        var result = planner.planWithoutBoundValues(
                rowSecuredRequest(connection, List.of("20240101")));

        assertThat(result.plan().children().getFirst().detail()).isNull();
        assertThat(result.plan().children().getFirst().estimatedRows()).isEqualTo(4.0);
        assertThat(result.rawPlan()).isNull();
    }

    @Test
    void supportsMysqlAndMariadb() {
        assertThat(planner.supportedTypes()).containsExactlyInAnyOrder(DbType.MYSQL, DbType.MARIADB);
    }

    @Test
    void parsesQueryBlockTablesAndEstimate() throws SQLException {
        var connection = answering("""
                { "query_block": {
                    "select_id": 1,
                    "cost_info": { "query_cost": "120.50" },
                    "table": {
                        "table_name": "users",
                        "access_type": "ALL",
                        "rows_examined_per_scan": 1000,
                        "rows_produced_per_join": 800,
                        "cost_info": { "read_cost": "100.00" },
                        "attached_condition": "(`db`.`users`.`age` > 21)"
                    }
                } }""");

        var result = planner.plan(request(connection));

        assertThat(result.supported()).isTrue();
        assertThat(result.estimatedRows()).isEqualTo(800L);
        assertThat(result.plan().operation()).isEqualTo("query_block");
        assertThat(result.plan().estimatedCost()).isEqualTo(120.50);
        assertThat(result.plan().children()).hasSize(1);
        var table = result.plan().children().getFirst();
        assertThat(table.operation()).isEqualTo("ALL");
        assertThat(table.target()).isEqualTo("users");
        assertThat(table.estimatedRows()).isEqualTo(800.0);
        assertThat(table.estimatedCost()).isEqualTo(100.0);
        assertThat(table.detail()).contains("age");
        assertThat(table.attributes())
                .containsEntry("access_type", "ALL")
                .containsEntry("rows_examined_per_scan", "1000")
                .containsEntry("read_cost", "100.00")
                .doesNotContainKey("attached_condition");
        assertThat(result.plan().attributes())
                .containsEntry("select_id", "1")
                .containsEntry("query_cost", "120.50");
    }

    @Test
    void tableAccessCarriesIndexChoiceAndPartitionsAsAttributes() throws SQLException {
        var connection = answering("""
                { "query_block": { "select_id": 1,
                    "table": { "table_name": "orders", "partitions": ["p2024", "p2025"],
                        "access_type": "range", "possible_keys": ["idx_created", "idx_user"],
                        "key": "idx_created", "used_key_parts": ["created_at"],
                        "key_length": "5", "ref": ["const"], "rows_examined_per_scan": 40,
                        "rows_produced_per_join": 12, "filtered": "30.00", "using_index": true,
                        "index_condition": "(`db`.`orders`.`created_at` > '2024-01-01')",
                        "used_columns": ["id", "created_at"] }
                } }""");

        var table = planner.plan(request(connection)).plan().children().getFirst();

        assertThat(table.attributes()).containsExactly(
                java.util.Map.entry("partitions", "p2024, p2025"),
                java.util.Map.entry("access_type", "range"),
                java.util.Map.entry("possible_keys", "idx_created, idx_user"),
                java.util.Map.entry("key", "idx_created"),
                java.util.Map.entry("used_key_parts", "created_at"),
                java.util.Map.entry("key_length", "5"),
                java.util.Map.entry("ref", "const"),
                java.util.Map.entry("rows_examined_per_scan", "40"),
                java.util.Map.entry("rows_produced_per_join", "12"),
                java.util.Map.entry("filtered", "30.00"),
                java.util.Map.entry("using_index", "true"),
                java.util.Map.entry("using_index_condition", "true"));
        assertThat(table.attributes().toString()).doesNotContain("2024-01-01");
    }

    @Test
    void keepsSortGroupAndSubqueryStructure() throws SQLException {
        var connection = answering("""
                { "query_block": { "select_id": 1,
                    "ordering_operation": { "using_filesort": true,
                        "sort_key": "`db`.`a`.`secret` = 'x'",
                        "grouping_operation": { "using_temporary_table": true,
                            "nested_loop": [
                                { "table": { "table_name": "a", "access_type": "ALL", "rows": 7,
                                    "attached_subqueries": [
                                        { "dependent": true, "cacheable": false,
                                          "query_block": { "select_id": 2,
                                            "table": { "table_name": "c", "access_type": "ref",
                                                "rows_produced_per_join": 90 } } } ] } },
                                { "table": { "table_name": "b", "access_type": "eq_ref",
                                    "rows_produced_per_join": 3 } } ] } }
                } }""");

        var result = planner.plan(request(connection));

        var ordering = result.plan().children().getFirst();
        assertThat(ordering.operation()).isEqualTo("ordering_operation");
        assertThat(ordering.attributes()).containsOnly(java.util.Map.entry("using_filesort", "true"));
        var grouping = ordering.children().getFirst();
        assertThat(grouping.attributes()).containsEntry("using_temporary_table", "true");
        var loop = grouping.children().getFirst();
        assertThat(loop.children()).extracting(p -> p.target()).containsExactly("a", "b");
        var subqueries = loop.children().getFirst().children().getFirst();
        assertThat(subqueries.operation()).isEqualTo("attached_subqueries");
        var block = subqueries.children().getFirst();
        assertThat(block.operation()).isEqualTo("query_block");
        assertThat(block.attributes())
                .containsEntry("dependent", "true")
                .containsEntry("cacheable", "false")
                .containsEntry("select_id", "2");
        assertThat(block.children().getFirst().target()).isEqualTo("c");
        // the largest per-table figure anywhere in the tree, subqueries included
        assertThat(result.estimatedRows()).isEqualTo(90L);
    }

    @Test
    void readsMariaDbShapedPlan() throws SQLException {
        var connection = answering("""
                { "query_block": { "select_id": 1, "cost": 0.0125,
                    "filesort": { "sort_key": "t1.a",
                        "temporary_table": {
                            "nested_loop": [
                                { "table": { "table_name": "t1", "access_type": "ALL",
                                    "loops": 1, "rows": 20, "cost": 0.01, "filtered": 100 } },
                                { "block-nl-join": {
                                    "table": { "table_name": "t2", "access_type": "ALL",
                                        "rows": 300, "filtered": 10 },
                                    "buffer_type": "flat", "join_type": "BNL",
                                    "attached_condition": "t2.b = t1.a" } } ] } },
                    "subqueries": [ { "query_block": { "select_id": 2,
                        "table": { "table_name": "t3", "access_type": "index",
                            "key": "PRIMARY", "rows": 5 } } } ]
                } }""");

        var result = planner.plan(request(connection));

        assertThat(result.estimatedRows()).isEqualTo(300L);
        assertThat(result.plan().estimatedCost()).isEqualTo(0.0125);
        var filesort = result.plan().children().getFirst();
        assertThat(filesort.operation()).isEqualTo("filesort");
        assertThat(filesort.attributes()).isEmpty();
        var loop = filesort.children().getFirst().children().getFirst();
        assertThat(loop.operation()).isEqualTo("nested_loop");
        var t1 = loop.children().getFirst();
        assertThat(t1.attributes()).containsEntry("rows", "20").containsEntry("loops", "1")
                .containsEntry("filtered", "100");
        assertThat(t1.estimatedCost()).isEqualTo(0.01);
        var bnl = loop.children().get(1);
        assertThat(bnl.operation()).isEqualTo("block-nl-join");
        assertThat(bnl.attributes()).containsEntry("join_type", "BNL")
                .doesNotContainKey("attached_condition");
        assertThat(bnl.children().getFirst().target()).isEqualTo("t2");
        var subquery = result.plan().children().get(1);
        assertThat(subquery.operation()).isEqualTo("subqueries");
        assertThat(subquery.children().getFirst().children().getFirst().attributes())
                .containsEntry("key", "PRIMARY");
    }

    @Test
    void unknownContainersAreDescendedSoNoTableIsDropped() throws SQLException {
        var connection = answering("""
                { "query_block": { "some_future_step": { "inputs": [
                    { "table": { "table_name": "x", "rows": 2 } } ] } } }""");

        var result = planner.plan(request(connection));

        assertThat(result.plan().children()).extracting(p -> p.target()).containsExactly("x");
        assertThat(result.plan().children().getFirst().operation()).isEqualTo("table");
    }

    @Test
    void returnsTheNativeTabularPlan() throws SQLException {
        var connection = answering("""
                { "query_block": { "table": { "table_name": "users", "rows": 4 } } }""");
        answerTabular(connection,
                List.of("id", "select_type", "table", "partitions", "key", "filtered", "Extra"),
                List.of(Arrays.asList("1", "SIMPLE", "users", null, null, "100.00",
                        "Using where; Using filesort")));

        var result = planner.plan(request(connection));

        assertThat(result.planTable().columns())
                .containsExactly("id", "select_type", "table", "partitions", "key", "filtered",
                        "Extra");
        assertThat(result.planTable().rows()).containsExactly(
                Arrays.asList("1", "SIMPLE", "users", null, null, "100.00",
                        "Using where; Using filesort"));
        verify(connection, never()).prepareStatement(startsWith("EXPLAIN EXTENDED"));
        verify(connection, never()).prepareStatement(startsWith("EXPLAIN PARTITIONS"));
    }

    @Test
    void theDisclosurePlanFetchesNoTabularPlanAndDropsPartitionsWhenAValueWasBound()
            throws SQLException {
        var connection = answering("""
                { "query_block": { "table": { "table_name": "users", "rows": 4,
                    "partitions": ["p_tenant_42"], "key": "idx_tenant",
                    "attached_condition": "(`db`.`users`.`tenant` = 42)" } } }""");
        answerTabular(connection, List.of("id", "partitions"), List.of(List.of("1", "p_tenant_42")));
        var request = new DryRunPlanRequest(connection, "SELECT * FROM users", List.of(42),
                QueryType.SELECT, "mysql", Duration.ofSeconds(30), Set.of(), clock.instant(), clock);

        var result = planner.planWithoutBoundValues(request);

        assertThat(result.planTable()).isNull();
        verify(connection, never()).prepareStatement("EXPLAIN SELECT * FROM users");
        var table = result.plan().children().getFirst();
        assertThat(table.attributes()).containsEntry("key", "idx_tenant")
                .doesNotContainKey("partitions");
        assertThat(result.toString()).doesNotContain("p_tenant_42");
    }

    @Test
    void theDisclosurePlanKeepsPartitionsWhenNoValueWasBound() throws SQLException {
        var connection = answering("""
                { "query_block": { "table": { "table_name": "users", "rows": 4,
                    "partitions": ["p2025"] } } }""");

        var result = planner.planWithoutBoundValues(request(connection));

        assertThat(result.plan().children().getFirst().attributes())
                .containsEntry("partitions", "p2025");
        assertThat(result.planTable()).isNull();
    }

    @Test
    void aBareExplainThatAnswersWithPlanTextIsNotTakenForTheTabularPlan() throws SQLException {
        // explain_format=TREE (MySQL 8.0.32+): one "EXPLAIN" column of text, predicates included.
        var connection = answering("""
                { "query_block": { "table": { "table_name": "users", "rows": 4 } } }""");
        answerTabular(connection, List.of("EXPLAIN"),
                List.of(List.of("-> Filter: (users.email = 'dana@acme.example')")));

        var result = planner.plan(request(connection));

        assertThat(result.planTable()).isNull();
        assertThat(result.plan()).isNotNull();
    }

    @Test
    void anEmptyTabularPlanIsLeftOut() throws SQLException {
        var connection = answering("""
                { "query_block": { "table": { "table_name": "users", "rows": 4 } } }""");
        answerTabular(connection, List.of("id"), List.of());

        assertThat(planner.plan(request(connection)).planTable()).isNull();
    }

    @Test
    void collectsNestedLoopTables() throws SQLException {
        var connection = answering("""
                { "query_block": { "nested_loop": [
                    { "table": { "table_name": "a", "access_type": "ref", "rows_produced_per_join": 10 } },
                    { "table": { "table_name": "b", "access_type": "eq_ref", "rows_produced_per_join": 50 } }
                ] } }""");

        var result = planner.plan(request(connection));

        assertThat(result.estimatedRows()).isEqualTo(50L);
        var loop = result.plan().children().getFirst();
        assertThat(loop.operation()).isEqualTo("nested_loop");
        assertThat(loop.target()).isNull();
        assertThat(loop.children()).extracting(p -> p.target()).containsExactly("a", "b");
        assertThat(result.planTable()).isNull();
    }

    @Test
    void unparseableJsonStillReturnsRaw() throws SQLException {
        var connection = answering("not json");

        var result = planner.plan(request(connection));

        assertThat(result.supported()).isTrue();
        assertThat(result.plan()).isNull();
        assertThat(result.rawPlan()).isEqualTo("not json");
    }

    @Test
    void mariaDbTabularPlanGainsFilteredAndPartitionsFromTheirOwnStatements() throws SQLException {
        var connection = answering("""
                { "query_block": { "table": { "table_name": "users", "rows": 4 } } }""");
        answerTabular(connection, List.of("id", "table", "rows", "Extra"),
                List.of(List.of("1", "users", "4", "Using where")));
        answerTabular(connection, "EXPLAIN EXTENDED",
                List.of("id", "table", "rows", "filtered", "Extra"),
                List.of(List.of("1", "users", "4", "25.00", "Using where")));
        answerTabular(connection, "EXPLAIN PARTITIONS",
                List.of("id", "table", "partitions", "rows", "Extra"),
                List.of(List.of("1", "users", "p2025", "4", "Using where")));

        var table = planner.plan(request(connection)).planTable();

        assertThat(table.columns())
                .containsExactly("id", "table", "partitions", "rows", "filtered", "Extra");
        assertThat(table.rows())
                .containsExactly(List.of("1", "users", "p2025", "4", "25.00", "Using where"));
    }

    @Test
    void aRefusedOrMismatchedFollowUpLeavesThePlainTabularPlan() throws SQLException {
        var connection = answering("""
                { "query_block": { "table": { "table_name": "users", "rows": 4 } } }""");
        answerTabular(connection, List.of("id", "table"), List.of(List.of("1", "users")));
        // EXPLAIN EXTENDED is refused (the default stub); EXPLAIN PARTITIONS disagrees on rows.
        answerTabular(connection, "EXPLAIN PARTITIONS", List.of("id", "table", "partitions"),
                List.of(List.of("1", "users", "p1"), List.of("2", "other", "p2")));

        var table = planner.plan(request(connection)).planTable();

        assertThat(table.columns()).containsExactly("id", "table");
        assertThat(table.rows()).containsExactly(List.of("1", "users"));
    }
}
