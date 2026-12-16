package com.bablsoft.accessflow.apigov.internal.routing;

import com.bablsoft.accessflow.apigov.api.ApiRoutingConditions;
import com.bablsoft.accessflow.core.api.RiskLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Converts between the stored {@code api_routing_policies.conditions} jsonb blob and the typed
 * {@link ApiRoutingConditions} the admin surface edits (#1330). Writing emits exactly the keys
 * {@link ApiRoutingPolicyEngine} reads. Reading never fails: a row written outside the admin API
 * still has to be listable so an admin can see and fix it, so anything the typed form cannot carry
 * is reported in {@link Decoded#unknownKeys()} instead.
 */
@Component
@RequiredArgsConstructor
public class ApiRoutingConditionCodec {

    /** Reported when the stored blob is not a JSON object at all — the engine never matches it. */
    public static final String WHOLE_BLOB = "conditions";

    private static final String WRITE = "write";
    private static final String VERBS = "verbs";
    private static final String OPERATIONS = "operations";
    private static final String MIN_RISK_LEVEL = "minRiskLevel";
    private static final String BUDGET_EXHAUSTED = "budgetExhausted";
    private static final String MIN_BUDGET_USED_PERCENT = "minBudgetUsedPercent";
    private static final Set<String> KNOWN = Set.of(WRITE, VERBS, OPERATIONS, MIN_RISK_LEVEL,
            BUDGET_EXHAUSTED, MIN_BUDGET_USED_PERCENT);

    private final ObjectMapper objectMapper;

    /** The typed conditions plus the stored keys that did not fit them. */
    public record Decoded(ApiRoutingConditions conditions, List<String> unknownKeys) {
    }

    public String toJson(ApiRoutingConditions conditions) {
        var node = objectMapper.createObjectNode();
        if (conditions != null) {
            if (conditions.write() != null) {
                node.put(WRITE, conditions.write().booleanValue());
            }
            putStrings(node, VERBS, conditions.verbs());
            putStrings(node, OPERATIONS, conditions.operations());
            if (conditions.minRiskLevel() != null) {
                node.put(MIN_RISK_LEVEL, conditions.minRiskLevel().name());
            }
            if (conditions.budgetExhausted() != null) {
                node.put(BUDGET_EXHAUSTED, conditions.budgetExhausted().booleanValue());
            }
            if (conditions.minBudgetUsedPercent() != null) {
                node.put(MIN_BUDGET_USED_PERCENT, conditions.minBudgetUsedPercent().intValue());
            }
        }
        return objectMapper.writeValueAsString(node);
    }

    public Decoded fromJson(String json) {
        if (json == null || json.isBlank()) {
            return new Decoded(ApiRoutingConditions.NONE, List.of());
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(json);
        } catch (RuntimeException ex) {
            return new Decoded(ApiRoutingConditions.NONE, List.of(WHOLE_BLOB));
        }
        if (!root.isObject()) {
            return new Decoded(ApiRoutingConditions.NONE, List.of(WHOLE_BLOB));
        }
        var unknown = new ArrayList<String>();
        for (var property : root.properties()) {
            if (!KNOWN.contains(property.getKey())) {
                unknown.add(property.getKey());
            }
        }
        var conditions = new ApiRoutingConditions(
                bool(root, WRITE, unknown),
                strings(root, VERBS, unknown),
                strings(root, OPERATIONS, unknown),
                riskLevel(root, unknown),
                bool(root, BUDGET_EXHAUSTED, unknown),
                integer(root, unknown));
        return new Decoded(conditions, List.copyOf(unknown));
    }

    private static void putStrings(ObjectNode node, String field, List<String> values) {
        if (values == null || values.isEmpty()) {
            return;
        }
        var array = node.putArray(field);
        values.forEach(array::add);
    }

    private static Boolean bool(JsonNode root, String field, List<String> unknown) {
        var node = root.get(field);
        if (node == null) {
            return null;
        }
        if (!node.isBoolean()) {
            unknown.add(field);
            return null;
        }
        return node.booleanValue();
    }

    private static List<String> strings(JsonNode root, String field, List<String> unknown) {
        var node = root.get(field);
        if (node == null) {
            return List.of();
        }
        if (!node.isArray()) {
            unknown.add(field);
            return List.of();
        }
        var values = new ArrayList<String>();
        for (var element : node) {
            if (!element.isString()) {
                unknown.add(field);
                return List.of();
            }
            values.add(element.stringValue());
        }
        return values;
    }

    private static RiskLevel riskLevel(JsonNode root, List<String> unknown) {
        var node = root.get(MIN_RISK_LEVEL);
        if (node == null) {
            return null;
        }
        if (node.isString()) {
            try {
                return RiskLevel.valueOf(node.stringValue().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                // Falls through: an unknown level is reported, exactly like a wrong type.
            }
        }
        unknown.add(MIN_RISK_LEVEL);
        return null;
    }

    private static Integer integer(JsonNode root, List<String> unknown) {
        var node = root.get(MIN_BUDGET_USED_PERCENT);
        if (node == null) {
            return null;
        }
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            unknown.add(MIN_BUDGET_USED_PERCENT);
            return null;
        }
        return node.intValue();
    }
}
