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
import java.util.List;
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
 * under {@code plan_cache_mode = force_generic_plan}, then {@code EXPLAIN EXECUTE} with {@code NULL}
 * arguments, which a generic plan never reads. {@code EXPLAIN (GENERIC_PLAN)} is not usable here:
 * over pgjdbc's extended protocol {@code $n} becomes a protocol parameter that demands a bound
 * value, and a bound value is inlined again. When the generic plan is unavailable (server before
 * 12, any SQL error) or its tree differs in shape from the bound one, the text is dropped instead.
 */
@Component
class PostgresDryRunPlanner implements DryRunPlanner {

    private static final Logger log = LoggerFactory.getLogger(PostgresDryRunPlanner.class);

    /** {@code plan_cache_mode} — and so a forced generic plan — arrived in PostgreSQL 12. */
    private static final int MIN_GENERIC_PLAN_VERSION = 12;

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
        var redacted = PlanRedaction.withoutPredicateText(bound);
        if (!bound.supported() || bound.plan() == null || request.numberedSql() == null
                || request.binds().isEmpty()) {
            return redacted;
        }
        return genericTree(request)
                .flatMap(generic -> withGenericDetail(bound.plan(), generic))
                .map(tree -> new QueryDryRunResult(true, bound.engineId(), bound.queryType(),
                        bound.estimatedRows(), bound.estimatedBytesScanned(), tree, null,
                        bound.appliedRowSecurityPolicyIds(), request.elapsed(), null))
                .orElse(redacted);
    }

    /**
     * Plans {@code numberedSql} as a generic plan and never sends a bound value: only the statement
     * text, a random statement name and one {@code NULL} per placeholder reach the server. Session
     * state is restored best-effort; empty on any SQL error.
     */
    private Optional<QueryPlanNode> genericTree(DryRunPlanRequest request) {
        var connection = request.connection();
        String name = "af_dry_run_" + UUID.randomUUID().toString().replace("-", "");
        boolean modeSet = false;
        boolean prepared = false;
        try {
            if (connection.getMetaData().getDatabaseMajorVersion() < MIN_GENERIC_PLAN_VERSION) {
                return Optional.empty();
            }
            execute(connection, "SET plan_cache_mode = force_generic_plan", request);
            modeSet = true;
            execute(connection, "PREPARE " + name + " AS " + request.numberedSql(), request);
            prepared = true;
            var arguments = String.join(", ",
                    Collections.nCopies(request.binds().size(), "NULL"));
            try (PreparedStatement explain = connection.prepareStatement(
                    "EXPLAIN (FORMAT JSON) EXECUTE " + name + "(" + arguments + ")")) {
                explain.setQueryTimeout(request.timeoutSeconds());
                try (ResultSet rs = explain.executeQuery()) {
                    return rs.next() ? Optional.ofNullable(parseTree(rs.getString(1)))
                            : Optional.empty();
                }
            }
        } catch (SQLException ex) {
            log.debug("PostgreSQL generic plan unavailable, dropping predicate text: {}",
                    ex.getMessage());
            return Optional.empty();
        } finally {
            if (prepared) {
                restore(connection, "DEALLOCATE " + name, request);
            }
            if (modeSet) {
                restore(connection, "RESET plan_cache_mode", request);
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

    private static void restore(Connection connection, String sql, DryRunPlanRequest request) {
        try {
            execute(connection, sql, request);
        } catch (SQLException ex) {
            log.warn("Could not restore the dry-run session ({}): {}", sql, ex.getMessage());
        }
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
        return Optional.of(new QueryPlanNode(bound.operation(), bound.target(),
                bound.estimatedRows(), bound.estimatedCost(), generic.detail(), children));
    }

    private QueryPlanNode parseTree(String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            JsonNode planNode = root.isArray() && !root.isEmpty()
                    ? root.get(0).get("Plan")
                    : root.get("Plan");
            return planNode != null ? toNode(planNode) : null;
        } catch (RuntimeException ex) {
            log.debug("Could not parse PostgreSQL EXPLAIN JSON, returning raw plan: {}",
                    ex.getMessage());
            return null;
        }
    }

    private static QueryPlanNode toNode(JsonNode node) {
        List<QueryPlanNode> children = new ArrayList<>();
        JsonNode plans = node.get("Plans");
        if (plans != null && plans.isArray()) {
            for (JsonNode child : plans) {
                children.add(toNode(child));
            }
        }
        return new QueryPlanNode(
                text(node, "Node Type"),
                firstNonNull(text(node, "Relation Name"), text(node, "Alias")),
                number(node, "Plan Rows"),
                number(node, "Total Cost"),
                firstNonNull(text(node, "Index Cond"), text(node, "Filter"),
                        text(node, "Hash Cond"), text(node, "Join Filter"),
                        text(node, "Recheck Cond")),
                children);
    }

    private static QueryDryRunResult result(DryRunPlanRequest request, Long estimated,
                                            QueryPlanNode tree, String json) {
        return QueryDryRunResult.of(request.engineId(), request.queryType(), estimated, tree, json,
                request.appliedRowSecurityPolicyIds(), request.elapsed());
    }
}
