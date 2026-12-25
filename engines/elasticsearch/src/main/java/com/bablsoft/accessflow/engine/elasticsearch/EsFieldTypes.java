package com.bablsoft.accessflow.engine.elasticsearch;

import tools.jackson.databind.JsonNode;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The mapped type of a field in every index a {@code GET /<target>/_mapping} response covers.
 *
 * <p>Row security filters with {@code term} / {@code terms}, which compare the policy value with
 * what the index holds. For an analysed field the index holds tokens, not the value: a policy for
 * tenant {@code acme} on a {@code text} field also matches {@code Acme West}, and its negation
 * matches every document whose value merely differs in case. {@link #isExact} names the types a
 * {@code term} compares whole.
 */
final class EsFieldTypes {

    /** Types whose indexed term is the whole value, so {@code term} is an exact comparison. */
    private static final Set<String> EXACT = Set.of(
            "keyword", "constant_keyword", "wildcard", "version", "boolean", "ip",
            "long", "integer", "short", "byte", "double", "float", "half_float", "scaled_float",
            "unsigned_long", "date", "date_nanos");

    private EsFieldTypes() {
    }

    static boolean isExact(String type) {
        return EXACT.contains(type);
    }

    /**
     * Every type {@code field} is mapped as across the response's indices; empty when no index
     * maps it, in which case no document holds a value for a {@code term} to compare.
     */
    static Set<String> typesOf(JsonNode mappingResponse, String field) {
        var types = new LinkedHashSet<String>();
        if (mappingResponse == null || !mappingResponse.isObject() || field == null) {
            return types;
        }
        for (var index : mappingResponse.properties()) {
            var mappings = index.getValue().path("mappings");
            var type = typeOf(mappings, field, true);
            if (type != null) {
                types.add(type);
            }
        }
        return types;
    }

    private static String typeOf(JsonNode mappings, String field, boolean followAlias) {
        var runtime = mappings.path("runtime").path(field);
        if (runtime.isObject()) {
            return runtime.path("type").asString("runtime");
        }
        var node = mappings;
        var segments = field.split("\\.");
        for (int i = 0; i < segments.length; i++) {
            var property = node.path("properties").path(segments[i]);
            if (!property.isObject()) {
                // The last segment may name a multi-field: ssn.keyword under the field ssn.
                property = i == segments.length - 1 ? node.path("fields").path(segments[i]) : property;
                if (!property.isObject()) {
                    return null;
                }
            }
            node = property;
        }
        var type = node.path("type").asString(node.path("properties").isObject() ? "object" : "");
        if (followAlias && "alias".equals(type) && node.path("path").isString()) {
            var target = typeOf(mappings, node.path("path").asString(), false);
            return target == null ? "alias" : target;
        }
        return type.isEmpty() ? "object" : type;
    }
}
