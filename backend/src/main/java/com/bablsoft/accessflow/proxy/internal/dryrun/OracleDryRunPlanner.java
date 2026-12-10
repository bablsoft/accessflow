package com.bablsoft.accessflow.proxy.internal.dryrun;

import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryDryRunResult;
import com.bablsoft.accessflow.core.api.QueryPlanNode;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Oracle dry-run via {@code EXPLAIN PLAN SET STATEMENT_ID = '…' FOR <sql>}, which populates the
 * scratch {@code PLAN_TABLE} <em>without</em> executing the statement; the rows are then read back
 * and the planner's own rows deleted in a {@code finally}. The user's tables are never touched. The
 * root {@code CARDINALITY} is the estimate. A missing {@code PLAN_TABLE} surfaces as the translated
 * SQL error. The remaining structural {@code PLAN_TABLE} columns — optimizer, bytes, CPU / IO cost,
 * partition range — become node attributes, and the access / filter predicates the node's
 * {@code detail} (#1341).
 */
@Component
class OracleDryRunPlanner implements DryRunPlanner {

    /** {@code PLAN_TABLE} columns surfaced as attributes, in display order. */
    private static final List<String> ATTRIBUTE_COLUMNS = List.of(
            "object_owner", "object_type", "optimizer", "bytes", "cpu_cost", "io_cost",
            "temp_space", "time", "partition_start", "partition_stop", "partition_id",
            "distribution");

    @Override
    public Set<DbType> supportedTypes() {
        return Set.of(DbType.ORACLE);
    }

    @Override
    public QueryDryRunResult plan(DryRunPlanRequest request) throws SQLException {
        var connection = request.connection();
        String statementId = "af" + UUID.randomUUID().toString().replace("-", "").substring(0, 26);
        try {
            try (PreparedStatement explain = connection.prepareStatement(
                    "EXPLAIN PLAN SET STATEMENT_ID = '" + statementId + "' FOR " + request.sql())) {
                explain.setQueryTimeout(request.timeoutSeconds());
                request.bind(explain);
                explain.execute();
            }
            QueryPlanNode tree = readPlan(connection, statementId);
            Long estimated = tree != null && tree.estimatedRows() != null
                    ? Math.round(tree.estimatedRows())
                    : null;
            return QueryDryRunResult.of(request.engineId(), request.queryType(), estimated, tree,
                    null, request.appliedRowSecurityPolicyIds(), request.elapsed());
        } finally {
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM plan_table WHERE statement_id = ?")) {
                delete.setString(1, statementId);
                delete.executeUpdate();
            } catch (SQLException ignored) {
                // best-effort cleanup; the row ages out of PLAN_TABLE regardless
            }
        }
    }

    /**
     * Reads the plan with the #1341 columns; a site whose {@code PLAN_TABLE} predates one of them
     * (an old {@code utlxplan} table) gets the core columns alone rather than an error.
     */
    private QueryPlanNode readPlan(Connection connection, String statementId)
            throws SQLException {
        try {
            return readPlan(connection, statementId, true);
        } catch (SQLException ex) {
            return readPlan(connection, statementId, false);
        }
    }

    private QueryPlanNode readPlan(Connection connection, String statementId, boolean detailed)
            throws SQLException {
        var nodes = new LinkedHashMap<Integer, QueryPlanNode>();
        var childrenOf = new LinkedHashMap<Integer, List<Integer>>();
        Integer rootId = null;
        String extra = detailed
                ? ", " + String.join(", ", ATTRIBUTE_COLUMNS)
                        + ", access_predicates, filter_predicates "
                : " ";
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT id, parent_id, operation, options, object_name, cardinality, cost" + extra
                        + "FROM plan_table WHERE statement_id = ? ORDER BY id")) {
            select.setString(1, statementId);
            try (ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    int id = rs.getInt("id");
                    int parent = rs.getInt("parent_id");
                    boolean hasParent = !rs.wasNull();
                    String operation = rs.getString("operation");
                    String options = rs.getString("options");
                    String objectName = rs.getString("object_name");
                    double cardinality = rs.getDouble("cardinality");
                    Double rows = rs.wasNull() ? null : cardinality;
                    double cost = rs.getDouble("cost");
                    Double costValue = rs.wasNull() ? null : cost;
                    String op = options != null && !options.isBlank()
                            ? operation + " " + options
                            : operation;
                    nodes.put(id, new QueryPlanNode(op, objectName, rows, costValue,
                            detailed ? predicates(rs) : null, List.of(),
                            detailed ? attributes(rs) : Map.of()));
                    if (hasParent) {
                        childrenOf.computeIfAbsent(parent, k -> new ArrayList<>()).add(id);
                    } else {
                        rootId = id;
                    }
                }
            }
        }
        return rootId == null ? null : assemble(rootId, nodes, childrenOf);
    }

    private QueryPlanNode assemble(int id, Map<Integer, QueryPlanNode> nodes,
                                   Map<Integer, List<Integer>> childrenOf) {
        QueryPlanNode self = nodes.get(id);
        var childIds = childrenOf.get(id);
        if (childIds == null || childIds.isEmpty()) {
            return self;
        }
        var children = new ArrayList<QueryPlanNode>();
        for (int childId : childIds) {
            children.add(assemble(childId, nodes, childrenOf));
        }
        return self.withDetail(self.detail(), children);
    }

    private static Map<String, String> attributes(ResultSet rs) throws SQLException {
        var attributes = new LinkedHashMap<String, String>();
        for (String column : ATTRIBUTE_COLUMNS) {
            String value = rs.getString(column);
            if (value != null && !value.isBlank()) {
                attributes.put(column, value.trim());
            }
        }
        return attributes;
    }

    private static String predicates(ResultSet rs) throws SQLException {
        String access = rs.getString("access_predicates");
        String filter = rs.getString("filter_predicates");
        var parts = new ArrayList<String>();
        if (access != null && !access.isBlank()) {
            parts.add("access: " + access.trim());
        }
        if (filter != null && !filter.isBlank()) {
            parts.add("filter: " + filter.trim());
        }
        return parts.isEmpty() ? null : String.join("; ", parts);
    }
}
