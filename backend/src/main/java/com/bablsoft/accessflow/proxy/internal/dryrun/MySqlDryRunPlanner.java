package com.bablsoft.accessflow.proxy.internal.dryrun;

import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryDryRunResult;
import com.bablsoft.accessflow.core.api.QueryPlanNode;
import com.bablsoft.accessflow.core.api.QueryPlanTable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.bablsoft.accessflow.proxy.internal.dryrun.JsonPlanSupport.firstNonNull;
import static com.bablsoft.accessflow.proxy.internal.dryrun.JsonPlanSupport.number;
import static com.bablsoft.accessflow.proxy.internal.dryrun.JsonPlanSupport.text;

/**
 * MySQL / MariaDB dry-run via {@code EXPLAIN FORMAT=JSON <sql>} — plans without executing (only
 * {@code EXPLAIN ANALYZE} would run the statement, which we never emit). The {@code query_block}
 * JSON becomes a nested {@link QueryPlanNode} tree that keeps the plan's own structure — join
 * order, sort / group steps, subqueries, unions — and every table access carries its index choice,
 * partitions and row figures as attributes (#1341). MariaDB's different JSON shape is read by the
 * same walk: unknown containers are descended, so a table is never dropped. The estimate is the
 * largest per-table row figure; on any parse surprise the raw JSON is still returned.
 *
 * <p>A second, plain {@code EXPLAIN <sql>} supplies the classic tabular plan ({@code id},
 * {@code select_type}, {@code key}, {@code Extra}, …) as the {@link QueryPlanTable}; the JSON form
 * has no {@code select_type} or {@code Extra}. It is best-effort: a failure leaves the table out.
 * On MariaDB that takes up to three statements, because its plain form omits two columns.
 */
@Component
class MySqlDryRunPlanner implements DryRunPlanner {

    private static final Logger log = LoggerFactory.getLogger(MySqlDryRunPlanner.class);

    private static final int MAX_DEPTH = 40;
    private static final int MAX_TABLE_ROWS = 500;
    private static final String PARTITIONS = "partitions";

    /**
     * Every column the classic tabular {@code EXPLAIN} can return. A result set with any other
     * column is not that grid — a server with {@code explain_format=TREE} or {@code JSON} answers a
     * bare {@code EXPLAIN} with one column of plan text, predicates and literals included — and is
     * discarded, so the table can only ever hold these structural columns.
     */
    private static final Set<String> TABULAR_COLUMNS = Set.of(
            "id", "select_type", "table", PARTITIONS, "type", "possible_keys", "key", "key_len",
            "ref", "rows", "filtered", "Extra");

    /** Containers that are a plan step of their own and so become a node. */
    private static final Set<String> STRUCTURAL_KEYS = Set.of(
            "query_block", "nested_loop", "ordering_operation", "grouping_operation",
            "duplicates_removal", "windowing", "buffer_result", "union_result",
            "query_specifications", "attached_subqueries", "optimized_away_subqueries",
            "select_list_subqueries", "order_by_subqueries", "group_by_subqueries",
            "having_subqueries", "update_value_subqueries", "materialized_from_subquery",
            "insert_from", "subqueries", "filesort", "temporary_table", "read_sorted_file",
            "block-nl-join", "materialized", "expression_cache", "window_functions_computation");

    /**
     * The scalar fields of a structural step that are kept as attributes. An allow-list, because
     * the same objects also carry expression text ({@code sort_key}, {@code having_condition},
     * {@code const_condition}) that must stay out of {@link QueryPlanNode#attributes()}.
     */
    private static final List<String> STRUCTURAL_ATTRIBUTES = List.of(
            "select_id", "using_filesort", "using_temporary_table", "dependent", "cacheable",
            "message", "join_type", "buffer_type", "buffer_size", "cost", "table_name",
            "access_type", "using_temporary_table_for_materialization");

    /** The scalar / list fields of a table access kept as attributes, in display order. */
    private static final List<String> TABLE_ATTRIBUTES = List.of(
            "select_id", "partitions", "access_type", "possible_keys", "key", "used_key_parts",
            "key_length", "ref", "rows_examined_per_scan", "rows", "rows_produced_per_join",
            "filtered", "using_index", "using_index_for_group_by", "using_join_buffer",
            "using_MRR", "mrr_type", "loops", "cost", "message");

    private static final List<String> COST_ATTRIBUTES = List.of(
            "query_cost", "read_cost", "eval_cost", "prefix_cost", "sort_cost",
            "data_read_per_join");

    private final ObjectMapper objectMapper;

    MySqlDryRunPlanner(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public Set<DbType> supportedTypes() {
        return Set.of(DbType.MYSQL, DbType.MARIADB);
    }

    @Override
    public QueryDryRunResult plan(DryRunPlanRequest request) throws SQLException {
        var json = jsonPlan(request);
        var table = json.rawPlan() == null ? null : tabularPlan(request);
        return result(request, json).withPlanTable(table);
    }

    /** The parsed {@code EXPLAIN FORMAT=JSON}: estimate, tree (null when unparseable), raw text. */
    private record JsonPlan(Long estimatedRows, QueryPlanNode tree, String rawPlan) {
    }

    private JsonPlan jsonPlan(DryRunPlanRequest request) throws SQLException {
        request.connection().setReadOnly(request.readOnlyEligible());
        String explainSql = "EXPLAIN FORMAT=JSON " + request.sql();
        String json;
        try (PreparedStatement statement = request.connection().prepareStatement(explainSql)) {
            statement.setQueryTimeout(request.timeoutSeconds());
            request.bind(statement);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    return new JsonPlan(null, null, null);
                }
                json = rs.getString(1);
            }
        }
        QueryPlanNode tree = null;
        Double maxRows = null;
        try {
            JsonNode block = objectMapper.readTree(json).get("query_block");
            if (block != null) {
                var children = childNodes(block, 0);
                maxRows = maxTableRows(children);
                tree = new QueryPlanNode("query_block", null, maxRows,
                        firstNonNull(number(block.get("cost_info"), "query_cost"),
                                number(block, "cost")),
                        null, children, structuralAttributes(block));
            }
        } catch (RuntimeException ex) {
            log.debug("Could not parse MySQL EXPLAIN JSON, returning raw plan: {}", ex.getMessage());
        }
        Long estimated = maxRows != null ? Math.round(maxRows) : null;
        return new JsonPlan(estimated, tree, json);
    }

    /**
     * Connector/J substitutes the binds client-side, so {@code attached_condition} and the raw JSON
     * carry the values as literals; they are masked (#1094). The server may also have converted a
     * value it compared with a typed column ({@link ValueConversions#MYSQL}): a number or a year is
     * still caught by its numeric value, and a temporal literal holding more than a marker drops
     * the text. The attributes name indexes, access types and figures only — except
     * {@code partitions}: the server prunes on the inlined value, so on a table partitioned by a
     * row-security column the surviving partition is a function of that value, and it is dropped
     * whenever a value was bound. The tabular plan is not fetched at all here: it is never
     * persisted, so the estimate would only pay for statements whose result it throws away.
     */
    @Override
    public QueryDryRunResult planWithoutBoundValues(DryRunPlanRequest request)
            throws SQLException {
        var redacted = PlanRedaction.withBoundValuesRedacted(result(request, jsonPlan(request)),
                request.binds(), ValueConversions.MYSQL);
        return request.binds().isEmpty()
                ? redacted
                : PlanRedaction.withoutAttribute(redacted, PARTITIONS);
    }

    /**
     * The classic tabular {@code EXPLAIN}; {@code null} when the server refuses it. MySQL lists
     * {@code partitions} and {@code filtered} by default. MariaDB only adds them under
     * {@code EXPLAIN PARTITIONS} / {@code EXPLAIN EXTENDED}, and takes one modifier at a time, so
     * a column the plain form lacks is fetched with its own statement and merged in.
     */
    private static QueryPlanTable tabularPlan(DryRunPlanRequest request) {
        var table = tabular(request, "EXPLAIN ");
        if (table == null) {
            return null;
        }
        if (!table.columns().contains("filtered")) {
            var extended = tabular(request, "EXPLAIN EXTENDED ");
            if (extended != null && extended.rows().size() == table.rows().size()) {
                table = extended;
            }
        }
        if (!table.columns().contains(PARTITIONS)) {
            table = withPartitions(table, tabular(request, "EXPLAIN PARTITIONS "));
        }
        return table;
    }

    /** {@code table} with the {@code partitions} column of {@code source} placed after the table. */
    private static QueryPlanTable withPartitions(QueryPlanTable table, QueryPlanTable source) {
        int from = source == null ? -1 : source.columns().indexOf(PARTITIONS);
        if (from < 0 || source.rows().size() != table.rows().size()) {
            return table;
        }
        int at = table.columns().indexOf("table") + 1;
        var columns = new ArrayList<>(table.columns());
        columns.add(at, PARTITIONS);
        var rows = new ArrayList<List<String>>();
        for (int i = 0; i < table.rows().size(); i++) {
            var row = new ArrayList<>(table.rows().get(i));
            row.add(at, source.rows().get(i).get(from));
            rows.add(row);
        }
        return new QueryPlanTable(columns, rows);
    }

    private static QueryPlanTable tabular(DryRunPlanRequest request, String explain) {
        try (PreparedStatement statement =
                     request.connection().prepareStatement(explain + request.sql())) {
            statement.setQueryTimeout(request.timeoutSeconds());
            request.bind(statement);
            try (ResultSet rs = statement.executeQuery()) {
                var meta = rs.getMetaData();
                var columns = new ArrayList<String>();
                for (int i = 1; i <= meta.getColumnCount(); i++) {
                    columns.add(meta.getColumnLabel(i));
                }
                var rows = new ArrayList<List<String>>();
                while (rs.next() && rows.size() < MAX_TABLE_ROWS) {
                    var row = new ArrayList<String>();
                    for (int i = 1; i <= columns.size(); i++) {
                        row.add(rs.getString(i));
                    }
                    rows.add(row);
                }
                if (rows.isEmpty() || !TABULAR_COLUMNS.containsAll(columns)) {
                    return null;
                }
                return new QueryPlanTable(columns, rows);
            }
        } catch (SQLException ex) {
            // The server's message can quote the statement, values included — log the codes only.
            log.warn("'{}' failed (SQLState {}, code {}), leaving it out of the dry-run plan",
                    explain.trim(), ex.getSQLState(), ex.getErrorCode());
            return null;
        }
    }

    /** The plan steps directly inside {@code container}, in the order the server listed them. */
    private static List<QueryPlanNode> childNodes(JsonNode container, int depth) {
        var out = new ArrayList<QueryPlanNode>();
        if (container == null || depth > MAX_DEPTH) {
            return out;
        }
        if (container.isArray()) {
            for (JsonNode element : container) {
                out.addAll(elementNodes(element, depth + 1));
            }
            return out;
        }
        if (!container.isObject()) {
            return out;
        }
        for (var entry : container.properties()) {
            String key = entry.getKey();
            JsonNode value = entry.getValue();
            if ("table".equals(key) && value.isObject()) {
                out.add(tableNode(value, depth + 1));
            } else if (STRUCTURAL_KEYS.contains(key)) {
                structuralNode(key, value, depth + 1).ifPresent(out::add);
            } else if (value.isContainer()) {
                out.addAll(childNodes(value, depth + 1));
            }
        }
        return out;
    }

    /**
     * One array element. A subquery element wraps its {@code query_block} beside the
     * {@code dependent} / {@code cacheable} flags, which are carried onto that block's node.
     */
    private static List<QueryPlanNode> elementNodes(JsonNode element, int depth) {
        var nodes = childNodes(element, depth);
        if (nodes.size() != 1 || !element.isObject()) {
            return nodes;
        }
        var extra = structuralAttributes(element);
        if (extra.isEmpty()) {
            return nodes;
        }
        var node = nodes.getFirst();
        var merged = new LinkedHashMap<>(extra);
        merged.putAll(node.attributes());
        return List.of(new QueryPlanNode(node.operation(), node.target(), node.estimatedRows(),
                node.estimatedCost(), node.detail(), node.children(), merged));
    }

    private static Optional<QueryPlanNode> structuralNode(String key, JsonNode value,
                                                          int depth) {
        var children = childNodes(value, depth);
        var attributes = value.isObject() ? structuralAttributes(value) : Map.<String, String>of();
        if (children.isEmpty() && attributes.isEmpty()) {
            return Optional.empty();
        }
        Double cost = value.isObject()
                ? firstNonNull(number(value.get("cost_info"), "query_cost"), number(value, "cost"))
                : null;
        return Optional.of(new QueryPlanNode(key, null, null, cost, null, children, attributes));
    }

    private static QueryPlanNode tableNode(JsonNode table, int depth) {
        Double rows = firstNonNull(number(table, "rows_produced_per_join"),
                number(table, "rows_examined_per_scan"), number(table, "rows"));
        Double cost = firstNonNull(number(table.get("cost_info"), "read_cost"),
                number(table, "cost"));
        var attributes = new LinkedHashMap<String, String>();
        for (String field : TABLE_ATTRIBUTES) {
            put(attributes, field, table.get(field));
        }
        if (table.has("index_condition")) {
            attributes.put("using_index_condition", "true");
        }
        costAttributes(table, attributes);
        return new QueryPlanNode(
                firstNonNull(text(table, "access_type"), "table"),
                text(table, "table_name"),
                rows,
                cost,
                text(table, "attached_condition"),
                childNodes(table, depth),
                attributes);
    }

    private static Map<String, String> structuralAttributes(JsonNode node) {
        var attributes = new LinkedHashMap<String, String>();
        for (String field : STRUCTURAL_ATTRIBUTES) {
            put(attributes, field, node.get(field));
        }
        costAttributes(node, attributes);
        return attributes;
    }

    private static void costAttributes(JsonNode node, Map<String, String> attributes) {
        JsonNode costInfo = node.get("cost_info");
        if (costInfo != null && costInfo.isObject()) {
            for (String field : COST_ATTRIBUTES) {
                put(attributes, field, costInfo.get(field));
            }
        }
    }

    /** Adds a scalar, or a list of scalars joined with a comma; anything else is left out. */
    private static void put(Map<String, String> attributes, String key, JsonNode value) {
        String rendered = scalar(value);
        if (rendered == null && value != null && value.isArray()) {
            var parts = new ArrayList<String>();
            for (JsonNode element : value) {
                String part = scalar(element);
                if (part != null) {
                    parts.add(part);
                }
            }
            rendered = parts.isEmpty() ? null : String.join(", ", parts);
        }
        if (rendered != null) {
            attributes.put(key, rendered);
        }
    }

    private static String scalar(JsonNode value) {
        if (value == null || value.isNull() || value.isContainer()) {
            return null;
        }
        String s = value.isString() ? value.stringValue() : value.asString();
        return s == null || s.isBlank() ? null : s;
    }

    private static Double maxTableRows(List<QueryPlanNode> nodes) {
        Double max = null;
        for (QueryPlanNode node : nodes) {
            Double own = node.target() != null ? node.estimatedRows() : null;
            Double below = maxTableRows(node.children());
            for (Double candidate : new Double[] {own, below}) {
                if (candidate != null && (max == null || candidate > max)) {
                    max = candidate;
                }
            }
        }
        return max;
    }

    private static QueryDryRunResult result(DryRunPlanRequest request, JsonPlan plan) {
        return QueryDryRunResult.of(request.engineId(), request.queryType(),
                plan.estimatedRows(), plan.tree(), plan.rawPlan(),
                request.appliedRowSecurityPolicyIds(), request.elapsed());
    }
}
