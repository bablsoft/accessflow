package com.bablsoft.accessflow.proxy.internal.dryrun;

import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryDryRunResult;
import com.bablsoft.accessflow.core.api.QueryPlanNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.bablsoft.accessflow.proxy.internal.dryrun.JsonPlanSupport.firstNonNull;
import static com.bablsoft.accessflow.proxy.internal.dryrun.JsonPlanSupport.number;
import static com.bablsoft.accessflow.proxy.internal.dryrun.JsonPlanSupport.text;

/**
 * PostgreSQL dry-run via {@code EXPLAIN (FORMAT JSON) <sql>} — plans the statement without ever
 * executing it (no {@code ANALYZE}), so an {@code UPDATE}/{@code DELETE} is never run. The single
 * JSON row is parsed into a {@link QueryPlanNode} tree; the root {@code Plan Rows} is the estimate.
 *
 * <p>{@link #planWithoutBoundValues} (#1093) keeps predicate text that never saw a row-security
 * value: the figures and tree come from the bound plan as usual, and each node's {@code detail} is
 * taken from a generic plan of the same statement — {@code PREPARE} with {@code $n} placeholders
 * under {@code SET LOCAL plan_cache_mode = force_generic_plan}, then {@code EXPLAIN EXECUTE} with
 * {@code NULL} arguments, which a generic plan never reads. It all runs in one transaction that is
 * rolled back, so the session keeps neither the setting nor the statement. {@code EXPLAIN
 * (GENERIC_PLAN)} is not usable here: over pgjdbc's extended protocol {@code $n} becomes a protocol
 * parameter that demands a bound value, and a bound value is inlined again. The raw plan is the
 * bound one with each value masked (#1094). When the generic plan is unavailable (server before 12,
 * any SQL error) or its tree differs in shape from the bound one, the bound plan's own text is
 * masked instead.
 */
@Component
class PostgresDryRunPlanner implements DryRunPlanner {

    private static final Logger log = LoggerFactory.getLogger(PostgresDryRunPlanner.class);

    /** {@code plan_cache_mode} — and so a forced generic plan — arrived in PostgreSQL 12. */
    private static final int MIN_GENERIC_PLAN_VERSION = 12;

    /** The plan fields a node's {@code detail} is read from, in order of preference. */
    private static final List<String> DETAIL_FIELDS = List.of(
            "Index Cond", "Filter", "Hash Cond", "Join Filter", "Recheck Cond");

    /** What must agree, node for node, before a generic node's text may describe a bound one. */
    private static final List<String> SHAPE_FIELDS = List.of(
            "Node Type", "Join Type", "Parent Relationship", "Relation Name", "Alias",
            "Index Name");

    /**
     * The structural plan fields kept as node attributes (#1341). Conditions, filters, sort and
     * group keys and output lists are expression text and stay out.
     */
    private static final List<String> ATTRIBUTE_FIELDS = List.of(
            "Parent Relationship", "Subplan Name", "Join Type", "Strategy", "Partial Mode",
            "Operation", "Schema", "Alias", "Index Name", "Scan Direction", "CTE Name",
            "Function Name", "Startup Cost", "Plan Width", "Parallel Aware", "Async Capable",
            "Workers Planned", "Single Copy", "Inner Unique", "Hash Buckets", "Hash Batches",
            "Sort Method", "Sort Space Type", "Subplans Removed");

    private final ObjectMapper objectMapper;

    PostgresDryRunPlanner(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public Set<DbType> supportedTypes() {
        return Set.of(DbType.POSTGRESQL);
    }

    @Override
    public QueryDryRunResult plan(DryRunPlanRequest request) throws SQLException {
        request.connection().setReadOnly(request.readOnlyEligible());
        String explainSql = "EXPLAIN (FORMAT JSON) " + request.sql();
        String json;
        try (PreparedStatement statement = request.connection().prepareStatement(explainSql)) {
            statement.setQueryTimeout(request.timeoutSeconds());
            request.bind(statement);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    return result(request, null, null, null);
                }
                json = rs.getString(1);
            }
        }
        QueryPlanNode tree = parseTree(json);
        Long estimated = tree != null && tree.estimatedRows() != null
                ? Math.round(tree.estimatedRows())
                : null;
        return result(request, estimated, tree, json);
    }

    @Override
    public QueryDryRunResult planWithoutBoundValues(DryRunPlanRequest request)
            throws SQLException {
        var bound = plan(request);
        var redacted = PlanRedaction.withBoundValuesRedacted(bound, request.binds(),
                ValueConversions.NONE);
        if (bound.plan() == null || request.numberedSql() == null || request.binds().isEmpty()) {
            return redacted;
        }
        var boundRoot = planRoot(bound.rawPlan());
        return genericPlanJson(request)
                .filter(generic -> sameShape(boundRoot, planRoot(generic)))
                .map(this::parseTree)
                .flatMap(generic -> withGenericDetail(bound.plan(), generic))
                .map(tree -> new QueryDryRunResult(true, bound.engineId(), bound.queryType(),
                        bound.estimatedRows(), bound.estimatedBytesScanned(), tree,
                        redacted.rawPlan(), bound.appliedRowSecurityPolicyIds(),
                        request.elapsed(), null, bound.planTable()))
                .orElse(redacted);
    }

    /**
     * Plans {@code numberedSql} as a generic plan and never sends a bound value: only the statement
     * text, a random statement name and one {@code NULL} per placeholder reach the server. Empty on
     * any SQL error. {@code SET LOCAL} and the rollback keep the setting out of the pooled session,
     * also behind a transaction-pooling proxy; the statement is deallocated inside the transaction,
     * and again after it if the transaction failed first.
     */
    private Optional<String> genericPlanJson(DryRunPlanRequest request) {
        var connection = request.connection();
        String name = "af_dry_run_" + UUID.randomUUID().toString().replace("-", "");
        Boolean autoCommit = null;
        boolean prepared = false;
        try {
            if (connection.getMetaData().getDatabaseMajorVersion() < MIN_GENERIC_PLAN_VERSION) {
                return Optional.empty();
            }
            autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            execute(connection, "SET LOCAL plan_cache_mode = force_generic_plan", request);
            execute(connection, "PREPARE " + name + " AS " + request.numberedSql(), request);
            prepared = true;
            var arguments = String.join(", ",
                    Collections.nCopies(request.binds().size(), "NULL"));
            String json;
            try (PreparedStatement explain = connection.prepareStatement(
                    "EXPLAIN (FORMAT JSON) EXECUTE " + name + "(" + arguments + ")")) {
                explain.setQueryTimeout(request.timeoutSeconds());
                try (ResultSet rs = explain.executeQuery()) {
                    json = rs.next() ? rs.getString(1) : null;
                }
            }
            execute(connection, "DEALLOCATE " + name, request);
            prepared = false;
            return Optional.ofNullable(json);
        } catch (SQLException ex) {
            log.debug("PostgreSQL generic plan unavailable, dropping predicate text: {}",
                    ex.getMessage());
            return Optional.empty();
        } finally {
            if (autoCommit != null) {
                endTransaction(connection, autoCommit);
            }
            if (prepared) {
                deallocate(connection, name, request);
            }
        }
    }

    private static void execute(Connection connection, String sql, DryRunPlanRequest request)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setQueryTimeout(request.timeoutSeconds());
            statement.execute();
        }
    }

    /** Nothing was written, so the transaction is rolled back; that also ends {@code SET LOCAL}. */
    private static void endTransaction(Connection connection, boolean autoCommit) {
        try {
            connection.rollback();
        } catch (SQLException ex) {
            log.warn("Could not roll back the dry-run transaction: {}", ex.getMessage());
        }
        try {
            connection.setAutoCommit(autoCommit);
        } catch (SQLException ex) {
            log.warn("Could not restore autocommit after the dry-run: {}", ex.getMessage());
        }
    }

    private static void deallocate(Connection connection, String name,
                                   DryRunPlanRequest request) {
        try {
            execute(connection, "DEALLOCATE " + name, request);
        } catch (SQLException ex) {
            log.warn("Could not deallocate dry-run statement {}: {}", name, ex.getMessage());
        }
    }

    /**
     * Whether two EXPLAIN JSON plan trees have the same shape: per node the {@link #SHAPE_FIELDS},
     * which field the {@code detail} comes from, and the child count. A node that scans another
     * index, or filters where the other uses an index condition, does not match.
     */
    static boolean sameShape(JsonNode bound, JsonNode generic) {
        if (bound == null || generic == null) {
            return false;
        }
        for (var field : SHAPE_FIELDS) {
            if (!Objects.equals(text(bound, field), text(generic, field))) {
                return false;
            }
        }
        if (!Objects.equals(detailField(bound), detailField(generic))) {
            return false;
        }
        var boundChildren = children(bound);
        var genericChildren = children(generic);
        if (boundChildren.size() != genericChildren.size()) {
            return false;
        }
        for (int i = 0; i < boundChildren.size(); i++) {
            if (!sameShape(boundChildren.get(i), genericChildren.get(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * The bound tree with each node's {@code detail} replaced by the generic plan's, or empty when
     * the two trees differ in shape — then a node's text could describe a different operation.
     */
    static Optional<QueryPlanNode> withGenericDetail(QueryPlanNode bound, QueryPlanNode generic) {
        if (generic == null
                || !Objects.equals(bound.operation(), generic.operation())
                || !Objects.equals(bound.target(), generic.target())
                || bound.children().size() != generic.children().size()) {
            return Optional.empty();
        }
        var children = new ArrayList<QueryPlanNode>();
        for (int i = 0; i < bound.children().size(); i++) {
            var child = withGenericDetail(bound.children().get(i), generic.children().get(i));
            if (child.isEmpty()) {
                return Optional.empty();
            }
            children.add(child.get());
        }
        return Optional.of(bound.withDetail(generic.detail(), children));
    }

    private QueryPlanNode parseTree(String json) {
        JsonNode planNode = planRoot(json);
        return planNode != null ? toNode(planNode) : null;
    }

    private JsonNode planRoot(String json) {
        if (json == null) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(json);
            return root.isArray() && !root.isEmpty()
                    ? root.get(0).get("Plan")
                    : root.get("Plan");
        } catch (RuntimeException ex) {
            log.debug("Could not parse PostgreSQL EXPLAIN JSON, returning raw plan: {}",
                    ex.getMessage());
            return null;
        }
    }

    private static QueryPlanNode toNode(JsonNode node) {
        List<QueryPlanNode> children = new ArrayList<>();
        for (JsonNode child : children(node)) {
            children.add(toNode(child));
        }
        var detailField = detailField(node);
        return new QueryPlanNode(
                text(node, "Node Type"),
                firstNonNull(text(node, "Relation Name"), text(node, "Alias")),
                number(node, "Plan Rows"),
                number(node, "Total Cost"),
                detailField != null ? text(node, detailField) : null,
                children,
                attributes(node));
    }

    private static Map<String, String> attributes(JsonNode node) {
        var attributes = new LinkedHashMap<String, String>();
        for (String field : ATTRIBUTE_FIELDS) {
            JsonNode value = node.get(field);
            if (value != null && value.isValueNode() && !value.isNull()) {
                String rendered = value.isString() ? value.stringValue() : value.asString();
                if (rendered != null && !rendered.isBlank()) {
                    attributes.put(field, rendered);
                }
            }
        }
        return attributes;
    }

    private static String detailField(JsonNode node) {
        for (var field : DETAIL_FIELDS) {
            if (text(node, field) != null) {
                return field;
            }
        }
        return null;
    }

    private static List<JsonNode> children(JsonNode node) {
        JsonNode plans = node.get("Plans");
        var out = new ArrayList<JsonNode>();
        if (plans != null && plans.isArray()) {
            plans.forEach(out::add);
        }
        return out;
    }

    private static QueryDryRunResult result(DryRunPlanRequest request, Long estimated,
                                            QueryPlanNode tree, String json) {
        return QueryDryRunResult.of(request.engineId(), request.queryType(), estimated, tree, json,
                request.appliedRowSecurityPolicyIds(), request.elapsed());
    }
}
