package com.bablsoft.accessflow.engine.elasticsearch;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.ResultColumn;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import tools.jackson.databind.JsonNode;

import java.sql.Types;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Materializes a page of Elasticsearch / OpenSearch search hits into the engine-neutral
 * {@link SelectExecutionResult}. Columns lead with the meta fields ({@code _id}, {@code _index}, and
 * {@code _score} only when no explicit sort is set, since a sorted search returns a null score),
 * then the ordered union of top-level {@code _source} field names across the page (so heterogeneous
 * documents still render as a table). Nested objects / arrays are preserved as {@link Map} /
 * {@link List} for the document view. Restricted columns and masking policies are applied per value
 * via the shared {@link ColumnMasker} — recursively, by dot-path, so a mask on {@code user.email}
 * redacts the nested leaf while the rest of {@code user} stays visible, and the top-level column is
 * flagged restricted when it or any descendant path has a rule.
 *
 * <p>Nothing else of a hit is returned — not its {@code sort} values, {@code fields},
 * {@code highlight}, {@code inner_hits}, {@code matched_queries} or {@code _explanation} — so
 * {@code _source} always shows a field under its own path, which is what {@link EsMaskMatcher}
 * matches. The one value that carries no path is {@code _score}; {@link EsScoreMask} decides from
 * the request whether it is computed from a masked field, and it is then {@code ***}.
 */
class EsResultMapper {

    private static final String SCORE = "_score";

    /** Masks by field path alone, for a caller that has no request to read. */
    SelectExecutionResult materializeSearch(JsonNode hits, boolean sortPresent, int maxRows,
                                            Duration duration, List<String> restrictedColumns,
                                            List<ColumnMaskDirective> columnMasks) {
        return materializeSearch(hits, sortPresent, maxRows, duration,
                new EsMaskMatcher(restrictedColumns, columnMasks), null);
    }

    /**
     * @param scoreMask the mask of {@code _score} when the request computes it from a masked field,
     *                  or {@code null}
     */
    SelectExecutionResult materializeSearch(JsonNode hits, boolean sortPresent, int maxRows,
                                            Duration duration, EsMaskMatcher matcher,
                                            EsScoreMask scoreMask) {
        var all = new ArrayList<JsonNode>();
        if (hits != null && hits.isArray()) {
            hits.forEach(all::add);
        }
        boolean truncated = all.size() > maxRows;
        var page = truncated ? all.subList(0, maxRows) : all;

        var columnNames = new LinkedHashSet<String>();
        columnNames.add("_id");
        columnNames.add("_index");
        if (!sortPresent) {
            columnNames.add(SCORE);
        }
        for (var hit : page) {
            var source = hit.get("_source");
            if (source != null && source.isObject()) {
                for (var entry : source.properties()) {
                    columnNames.add(entry.getKey());
                }
            }
        }

        var appliedPolicyIds = new LinkedHashSet<UUID>();
        boolean scoreMasked = scoreMask != null && !sortPresent;
        if (scoreMasked) {
            appliedPolicyIds.addAll(scoreMask.policyIds());
        }

        var columns = new ArrayList<ResultColumn>(columnNames.size());
        for (var name : columnNames) {
            boolean restricted = matcher.maskForPath(name) != null || matcher.hasRuleAtOrUnder(name)
                    || (scoreMasked && name.equals(SCORE));
            columns.add(new ResultColumn(name, Types.OTHER, columnType(name, page), restricted));
        }

        var rows = new ArrayList<List<Object>>(page.size());
        for (var hit : page) {
            var source = hit.get("_source");
            var row = new ArrayList<Object>(columnNames.size());
            for (var name : columnNames) {
                var value = valueOf(hit, source, name);
                row.add(scoreMasked && name.equals(SCORE) ? fullyMasked(value)
                        : maskValue(value, name, matcher, appliedPolicyIds));
            }
            rows.add(row);
        }
        return new SelectExecutionResult(columns, rows, rows.size(), truncated, duration,
                appliedPolicyIds);
    }

    private static Object fullyMasked(JsonNode value) {
        return value == null || value.isNull() || value.isMissingNode() ? null : ColumnMasker.FULL_MASK;
    }

    SelectExecutionResult materializeCount(long count, Duration duration) {
        var columns = List.of(new ResultColumn("count", Types.BIGINT, "long", false));
        var row = new ArrayList<Object>(1);
        row.add(count);
        return new SelectExecutionResult(columns, List.of(row), 1, false, duration);
    }

    private static JsonNode valueOf(JsonNode hit, JsonNode source, String name) {
        if (name.equals("_id") || name.equals("_index") || name.equals(SCORE)) {
            return hit.get(name);
        }
        return source != null && source.isObject() ? source.get(name) : null;
    }

    private static String columnType(String name, List<JsonNode> page) {
        if (name.equals("_id") || name.equals("_index")) {
            return "keyword";
        }
        if (name.equals(SCORE)) {
            return "double";
        }
        for (var hit : page) {
            var source = hit.get("_source");
            if (source != null && source.isObject()) {
                var value = source.get(name);
                if (value != null && !value.isNull()) {
                    return EsJson.esTypeName(value);
                }
            }
        }
        return "text";
    }

    private static Object maskValue(JsonNode value, String path, EsMaskMatcher matcher,
                                    LinkedHashSet<UUID> appliedPolicyIds) {
        if (value == null || value.isNull() || value.isMissingNode()) {
            return null;
        }
        var mask = matcher.maskForPath(path);
        if (mask != null) {
            if (mask.policyId() != null) {
                appliedPolicyIds.add(mask.policyId());
            }
            if (mask.strategy() == MaskingStrategy.FULL) {
                return ColumnMasker.FULL_MASK;
            }
            return ColumnMasker.apply(mask.strategy(), EsJson.scalarString(value), mask.params());
        }
        if (value.isObject()) {
            var out = new LinkedHashMap<String, Object>();
            for (var entry : value.properties()) {
                out.put(entry.getKey(), maskValue(entry.getValue(), path + "." + entry.getKey(),
                        matcher, appliedPolicyIds));
            }
            return out;
        }
        if (value.isArray()) {
            var out = new ArrayList<>(value.size());
            for (var element : value) {
                out.add(maskValue(element, path, matcher, appliedPolicyIds));
            }
            return out;
        }
        return EsJson.toJava(value);
    }
}
