package com.bablsoft.accessflow.proxy.internal.dryrun;

import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryType;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OracleDryRunPlannerTest {

    private final OracleDryRunPlanner planner = new OracleDryRunPlanner();
    private final Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);

    private DryRunPlanRequest request(Connection connection) {
        return new DryRunPlanRequest(connection, "SELECT * FROM users", List.of(), QueryType.SELECT,
                "oracle", Duration.ofSeconds(30), Set.of(), clock.instant(), clock);
    }

    @Test
    void supportsOracleOnly() {
        assertThat(planner.supportedTypes()).containsExactly(DbType.ORACLE);
    }

    @Test
    void readsPlanTableIntoTreeAndCleansUp() throws SQLException {
        var connection = mock(Connection.class);
        var explain = mock(PreparedStatement.class);
        var select = mock(PreparedStatement.class);
        var delete = mock(PreparedStatement.class);
        var rs = mock(ResultSet.class);
        when(connection.prepareStatement(startsWith("EXPLAIN PLAN"))).thenReturn(explain);
        when(connection.prepareStatement(startsWith("SELECT id"))).thenReturn(select);
        when(connection.prepareStatement(startsWith("DELETE"))).thenReturn(delete);
        when(select.executeQuery()).thenReturn(rs);

        when(rs.next()).thenReturn(true, true, false);
        when(rs.getInt("id")).thenReturn(0, 1);
        when(rs.getInt("parent_id")).thenReturn(0, 0);
        when(rs.getString("operation")).thenReturn("SELECT STATEMENT", "TABLE ACCESS");
        when(rs.getString("options")).thenReturn(null, "FULL");
        when(rs.getString("object_name")).thenReturn(null, "USERS");
        when(rs.getDouble("cardinality")).thenReturn(1000.0, 1000.0);
        when(rs.getDouble("cost")).thenReturn(50.0, 50.0);
        when(rs.getString("optimizer")).thenReturn("ALL_ROWS", null);
        when(rs.getString("bytes")).thenReturn(null, "64000");
        when(rs.getString("partition_start")).thenReturn(null, "1");
        when(rs.getString("partition_stop")).thenReturn(null, "4");
        when(rs.getString("access_predicates")).thenReturn(null, "\"ID\"=:1");
        when(rs.getString("filter_predicates")).thenReturn(null, "\"AGE\">21");
        // wasNull() order per row: [parent?, cardinality?, cost?]
        when(rs.wasNull()).thenReturn(true, false, false, false, false, false);

        var result = planner.plan(request(connection));

        assertThat(result.supported()).isTrue();
        assertThat(result.estimatedRows()).isEqualTo(1000L);
        assertThat(result.plan().operation()).isEqualTo("SELECT STATEMENT");
        assertThat(result.plan().children()).hasSize(1);
        assertThat(result.plan().children().getFirst().operation()).isEqualTo("TABLE ACCESS FULL");
        assertThat(result.plan().children().getFirst().target()).isEqualTo("USERS");
        assertThat(result.plan().attributes()).containsOnly(
                java.util.Map.entry("optimizer", "ALL_ROWS"));
        assertThat(result.plan().detail()).isNull();
        var access = result.plan().children().getFirst();
        assertThat(access.attributes()).containsExactly(
                java.util.Map.entry("bytes", "64000"),
                java.util.Map.entry("partition_start", "1"),
                java.util.Map.entry("partition_stop", "4"));
        assertThat(access.detail()).isEqualTo("access: \"ID\"=:1; filter: \"AGE\">21");
        verify(delete).executeUpdate();
    }

    @Test
    void aPlanTableWithoutTheNewerColumnsStillYieldsTheCorePlan() throws SQLException {
        var connection = mock(Connection.class);
        var explain = mock(PreparedStatement.class);
        var detailed = mock(PreparedStatement.class);
        var core = mock(PreparedStatement.class);
        var delete = mock(PreparedStatement.class);
        var rs = mock(ResultSet.class);
        when(connection.prepareStatement(startsWith("EXPLAIN PLAN"))).thenReturn(explain);
        when(connection.prepareStatement(startsWith("SELECT id"))).thenReturn(detailed, core);
        when(connection.prepareStatement(startsWith("DELETE"))).thenReturn(delete);
        when(detailed.executeQuery()).thenThrow(new SQLException("ORA-00904: invalid identifier"));
        when(core.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true, false);
        when(rs.getInt("id")).thenReturn(0);
        when(rs.getString("operation")).thenReturn("SELECT STATEMENT");
        when(rs.getDouble("cardinality")).thenReturn(7.0);
        when(rs.wasNull()).thenReturn(true, false, false);

        var result = planner.plan(request(connection));

        assertThat(result.plan().operation()).isEqualTo("SELECT STATEMENT");
        assertThat(result.estimatedRows()).isEqualTo(7L);
        assertThat(result.plan().attributes()).isEmpty();
        assertThat(result.plan().detail()).isNull();
        org.mockito.Mockito.verify(rs, org.mockito.Mockito.never()).getString("optimizer");
    }

    @Test
    void aLoneAccessOrFilterPredicateFormsTheDetail() throws SQLException {
        var connection = mock(Connection.class);
        var explain = mock(PreparedStatement.class);
        var select = mock(PreparedStatement.class);
        var delete = mock(PreparedStatement.class);
        var rs = mock(ResultSet.class);
        when(connection.prepareStatement(startsWith("EXPLAIN PLAN"))).thenReturn(explain);
        when(connection.prepareStatement(startsWith("SELECT id"))).thenReturn(select);
        when(connection.prepareStatement(startsWith("DELETE"))).thenReturn(delete);
        when(select.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true, true, false);
        when(rs.getInt("id")).thenReturn(0, 1);
        when(rs.getString("operation")).thenReturn("INDEX", "TABLE ACCESS");
        when(rs.getString("access_predicates")).thenReturn("\"ID\"=:1", " ");
        when(rs.getString("filter_predicates")).thenReturn(null, "\"AGE\">21");
        when(rs.wasNull()).thenReturn(true, false, false, false, false, false);

        var result = planner.plan(request(connection));

        assertThat(result.plan().detail()).isEqualTo("access: \"ID\"=:1");
        assertThat(result.plan().children().getFirst().detail()).isEqualTo("filter: \"AGE\">21");
    }
}
