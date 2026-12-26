package com.bablsoft.accessflow.engine.couchbase;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.ResultColumn;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.engine.couchbase.CouchbaseMaskPlan.Mask;

import java.sql.Types;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Materializes a page of SQL++ result rows into the engine-neutral {@link SelectExecutionResult}.
 * Columns are the ordered union of top-level field names across the page; each row aligns its
 * values to that order, with absent fields as {@code null}. Non-object rows ({@code SELECT RAW …})
 * surface as a single {@code value} column. A {@code SELECT *} page — where every row is a
 * single-key object wrapped under the FROM alias — is unwrapped so the document fields become the
 * columns; without the unwrap, {@code collection.field} masking refs could never match. Nested
 * objects/arrays are preserved as {@link Map}/{@link List} so the persisted JSON stays valid and
 * the UI can both flatten to a table and reconstruct the documents for the JSON view. Restricted
 * columns and masking policies are applied per value via the shared {@link ColumnMasker} — where
 * the name of a result field says so, and where the statement itself carries a masked field
 * ({@link CouchbaseMaskPlan}: under another name, inside a computed value, in a moved document) —
 * <em>recursively by dot-path</em> (AF-658) so a mask on {@code profile.ssn} redacts the nested
 * leaf while the rest of {@code profile} stays visible; a whole-field {@code FULL} mask collapses
 * the subtree, and a list is a fan-out point rather than a path segment, so
 * {@code contacts.email} covers every element — identical to the MongoDB engine.
 */
class CouchbaseResultMapper {

    SelectExecutionResult materialize(List<Object> fetched, String unwrapKey, int maxRows,
                                      Duration duration, List<String> restrictedColumns,
                                      List<ColumnMaskDirective> columnMasks) {
        return materialize(fetched, unwrapKey, maxRows, duration, restrictedColumns, columnMasks,
                CouchbaseMaskPlan.NONE);
    }

    /**
     * @param plan where the statement itself carries a masked field ({@link CouchbaseMaskScan}).
     *             A value is masked when the plan or the name of its field says so; the plan
     *             decides the strategy of a select item it names.
     */
    SelectExecutionResult materialize(List<Object> fetched, String unwrapKey, int maxRows,
                                      Duration duration, List<String> restrictedColumns,
                                      List<ColumnMaskDirective> columnMasks,
                                      CouchbaseMaskPlan plan) {
        boolean truncated = fetched.size() > maxRows;
        var page = truncated ? fetched.subList(0, maxRows) : fetched;
        // A row is unwrapped from under the keyspace alias only when the statement is a bare
        // SELECT *; any other single-key row is a select item, and the plan knows it by its name.
        var normalized = plan.opaque() ? opaqueRows(page)
                : toRowMaps(page, plan.active() && !plan.unwrap() ? null : unwrapKey);
        var rowsAsMaps = normalized.rows();

        var fieldOrder = new LinkedHashSet<String>();
        for (var row : rowsAsMaps) {
            fieldOrder.addAll(row.keySet());
        }
        var fields = new ArrayList<>(fieldOrder);
        var matcher = new MaskMatcher(restrictedColumns, columnMasks);
        boolean relocated = plan.relocated()
                || (plan.active() && plan.unwrap() && !normalized.unwrapped());
        var masking = new Masking(matcher, plan, relocated);
        if (plan.maskAll()) {
            masking.appliedPolicyIds.addAll(plan.policyIds());
        }

        var rows = new ArrayList<List<Object>>(rowsAsMaps.size());
        for (var rowMap : rowsAsMaps) {
            var row = new ArrayList<>(fields.size());
            for (var field : fields) {
                var raw = rowMap.get(field);
                // With no rules at all there is nothing to find, so skip the walk entirely rather
                // than deep-copying every document of a large result.
                row.add(matcher.isEmpty() && !plan.active() ? raw : masking.column(raw, field));
            }
            rows.add(row);
        }

        var columns = new ArrayList<ResultColumn>(fields.size());
        for (var field : fields) {
            var mask = matcher.maskForPath(field);
            var item = plan.columns().get(field.toLowerCase(Locale.ROOT));
            columns.add(new ResultColumn(field, Types.OTHER,
                    jsonTypeName(firstNonNull(rowsAsMaps, field)),
                    mask != null || matcher.hasRuleAtOrUnder(field) || plan.maskAll()
                            || item != null || masking.masks(field)));
            if (item != null) {
                masking.appliedPolicyIds.addAll(item.policyIds());
            } else if (mask != null && !plan.maskAll()) {
                masking.appliedPolicyIds.addAll(mask.mask().policyIds());
            }
        }
        return new SelectExecutionResult(columns, rows, rows.size(), truncated, duration,
                Set.copyOf(masking.appliedPolicyIds));
    }

    /**
     * @param unwrapped every row was the {@code SELECT *} wrapper and was replaced by the
     *                  document inside it
     */
    private record RowMaps(List<Map<String, Object>> rows, boolean unwrapped) {
    }

    /**
     * Normalize a page of parsed rows to per-row field maps. Object rows keep their fields;
     * scalar/array rows ({@code SELECT RAW}) become {@code {value: …}}. When every row is a
     * single-key object keyed by {@code unwrapKey} (the {@code SELECT *} wrapper), the inner
     * document is unwrapped.
     */
    @SuppressWarnings("unchecked")
    private static RowMaps toRowMaps(List<Object> page, String unwrapKey) {
        boolean unwrap = unwrapKey != null && !page.isEmpty();
        if (unwrap) {
            for (var row : page) {
                if (!(row instanceof Map<?, ?> map) || map.size() != 1
                        || !(map.get(unwrapKey) instanceof Map<?, ?>)) {
                    unwrap = false;
                    break;
                }
            }
        }
        var out = new ArrayList<Map<String, Object>>(page.size());
        for (var row : page) {
            if (unwrap) {
                out.add((Map<String, Object>) ((Map<?, ?>) row).get(unwrapKey));
            } else if (row instanceof Map<?, ?> map) {
                out.add((Map<String, Object>) map);
            } else {
                out.add(rawValueRow(row));
            }
        }
        return new RowMaps(out, unwrap || page.isEmpty());
    }

    /** Every row as one {@code value}: the names of its fields may come from masked data. */
    private static RowMaps opaqueRows(List<Object> page) {
        var out = new ArrayList<Map<String, Object>>(page.size());
        for (var row : page) {
            out.add(rawValueRow(row));
        }
        return new RowMaps(out, false);
    }

    /** A {@code SELECT RAW} scalar/array row; built by hand because the value may be null. */
    private static Map<String, Object> rawValueRow(Object row) {
        var map = new LinkedHashMap<String, Object>(1);
        map.put("value", row);
        return map;
    }

    /** Masks the values of one result: what the plan says, and what the name of a field says. */
    private static final class Masking {

        /** The name the server gives a select item that has none: {@code $1}, {@code $2}, … */
        private static final Pattern UNNAMED = Pattern.compile("\\$\\d+");

        private final MaskMatcher matcher;
        private final CouchbaseMaskPlan plan;
        private final boolean relocated;
        private final LinkedHashSet<UUID> appliedPolicyIds = new LinkedHashSet<>();
        private final Set<String> maskedColumns = new HashSet<>();
        private String column;

        Masking(MaskMatcher matcher, CouchbaseMaskPlan plan, boolean relocated) {
            this.matcher = matcher;
            this.plan = plan;
            this.relocated = relocated;
        }

        /** Whether a value of this result column was masked, at any depth. */
        boolean masks(String field) {
            return maskedColumns.contains(field);
        }

        Object column(Object value, String field) {
            column = field;
            if (value == null) {
                return null;
            }
            if (plan.maskAll()) {
                maskedColumns.add(field);
                return ColumnMasker.FULL_MASK;
            }
            var item = plan.columns().get(field.toLowerCase(Locale.ROOT));
            if (item == null) {
                return walk(value, field, field);
            }
            if (plan.spread()) {
                // the field may also be one the statement returned under its own name
                var byName = matcher.maskForPath(field);
                if (byName != null && !byName.mask().rendersLike(item)) {
                    return apply(Mask.full(union(item.policyIds(), byName.mask().policyIds())),
                            value);
                }
            }
            return apply(item, value);
        }

        private Object walk(Object value, String path, String key) {
            if (value == null) {
                return null;
            }
            var mask = maskFor(path, key.toLowerCase(Locale.ROOT));
            if (mask != null) {
                return apply(mask, value);
            }
            if (value instanceof Map<?, ?> map) {
                var out = new LinkedHashMap<String, Object>();
                for (var entry : map.entrySet()) {
                    var name = String.valueOf(entry.getKey());
                    out.put(name, walk(entry.getValue(), path + "." + name, name));
                }
                return out;
            }
            // A list is a fan-out point, not a path segment: every element shares the parent path.
            if (value instanceof List<?> list) {
                var out = new ArrayList<>(list.size());
                for (var element : list) {
                    out.add(walk(element, path, key));
                }
                return out;
            }
            return value;
        }

        /**
         * The mask on one value: by its path, as always; when documents were moved, by its
         * field name or by the end of its path; and by a name the statement gave a masked value.
         * Sources that would render it differently give {@code ***}.
         */
        private Mask maskFor(String path, String key) {
            var byPath = matcher.maskForPath(path);
            var mask = byPath == null ? null : byPath.mask();
            if (relocated && (byPath == null || byPath.level() == 1)) {
                var byField = plan.fields().get(key);
                if (byField != null) {
                    mask = byField;
                } else if (mask == null) {
                    var byTail = matcher.maskForTail(path);
                    mask = byTail == null ? null : byTail.mask();
                }
            }
            var named = plan.names().get(key);
            if (named == null && plan.maskUnnamed() && UNNAMED.matcher(key).matches()) {
                named = Mask.full(Set.of());
            }
            if (named == null) {
                return mask;
            }
            if (mask == null || mask.rendersLike(named)) {
                return mask == null ? named
                        : new Mask(named.strategy(), named.params(),
                                union(named.policyIds(), mask.policyIds()));
            }
            return Mask.full(union(named.policyIds(), mask.policyIds()));
        }

        private Object apply(Mask mask, Object value) {
            appliedPolicyIds.addAll(mask.policyIds());
            maskedColumns.add(column);
            if (mask.strategy() == MaskingStrategy.FULL) {
                // Redact the whole subtree rather than leaking its keys and shape.
                return ColumnMasker.FULL_MASK;
            }
            if (value instanceof Map<?, ?> || value instanceof List<?>) {
                // The field holds an object or an array, or the statement put a document where
                // the field is expected (u AS ssn): a strategy written for one value would be
                // run over the text of the whole thing and show parts of it.
                return ColumnMasker.FULL_MASK;
            }
            return ColumnMasker.apply(mask.strategy(), String.valueOf(value), mask.params());
        }

        private static Set<UUID> union(Set<UUID> a, Set<UUID> b) {
            var out = new LinkedHashSet<>(a);
            out.addAll(b);
            return out;
        }
    }

    private static Object firstNonNull(List<Map<String, Object>> rows, String field) {
        for (var row : rows) {
            var value = row.get(field);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    static String jsonTypeName(Object value) {
        return switch (value) {
            case null -> "null";
            case String ignored -> "string";
            case Boolean ignored -> "boolean";
            case Number ignored -> "number";
            case Map<?, ?> ignored -> "object";
            case List<?> ignored -> "array";
            default -> "string";
        };
    }

    /**
     * Resolves the masking that applies to a (possibly nested) field path, extending the SQL
     * {@code ColumnMaskResolver} precedence to dot-paths: the most qualified ref wins, so a
     * {@code collection.<path>} form beats an exact-path ref, which beats a bare last-segment
     * match; an unmatched bare restricted-columns entry defaults to {@link MaskingStrategy#FULL}.
     * {@link #hasRuleAtOrUnder(String)} lights up a top-level column's restricted flag when only a
     * nested field under it is masked, so an AF-447 tag on a nested dot-path — which the tag
     * derivation always writes collection-qualified — addresses the same leaf here (AF-658).
     *
     * <p>The <em>walk</em> matches the Elasticsearch mapper, but the <em>precedence</em> is
     * deliberately inverted: Elasticsearch ranks an exact path above a qualified one, while these
     * engines keep their pre-existing SQL-style most-qualified-wins order. Given both a
     * {@code profile.ssn} and a {@code users.profile.ssn} policy, MongoDB/Couchbase apply the
     * qualified one and Elasticsearch the exact one.
     */
    private static final class MaskMatcher {

        /**
         * @param level how the rule matched: 3 = qualified, 2 = the exact path, 1 = the last
         *              segment only
         */
        record AppliedMask(Mask mask, int level) {
        }

        private final List<DirectiveRef> directives = new ArrayList<>();
        private final List<String> restricted = new ArrayList<>();

        MaskMatcher(List<String> restrictedColumns, List<ColumnMaskDirective> columnMasks) {
            if (columnMasks != null) {
                for (var directive : columnMasks) {
                    if (directive != null && directive.columnRef() != null
                            && !directive.columnRef().isBlank()) {
                        directives.add(new DirectiveRef(
                                directive.columnRef().trim().toLowerCase(Locale.ROOT), directive));
                    }
                }
            }
            if (restrictedColumns != null) {
                for (var entry : restrictedColumns) {
                    if (entry != null && !entry.isBlank()) {
                        restricted.add(entry.trim().toLowerCase(Locale.ROOT));
                    }
                }
            }
        }

        boolean isEmpty() {
            return directives.isEmpty() && restricted.isEmpty();
        }

        AppliedMask maskForPath(String path) {
            var column = path.toLowerCase(Locale.ROOT);
            ColumnMaskDirective best = null;
            int bestLevel = 0;
            for (var ref : directives) {
                int level = matchLevel(ref.ref(), column);
                if (level > bestLevel) {
                    bestLevel = level;
                    best = ref.directive();
                }
            }
            if (best != null) {
                return new AppliedMask(maskOf(best), bestLevel);
            }
            for (var ref : restricted) {
                int level = matchLevel(ref, column);
                if (level > 0) {
                    return new AppliedMask(Mask.full(Set.of()), level);
                }
            }
            return null;
        }

        /**
         * The rule whose last two or more segments are the end of a longer path: the place a
         * nested field has inside a document that was itself put under another name
         * ({@code profile.ssn} at {@code doc.profile.ssn}).
         */
        AppliedMask maskForTail(String path) {
            var column = path.toLowerCase(Locale.ROOT);
            for (var ref : directives) {
                if (endsWithTailOf(column, ref.ref())) {
                    return new AppliedMask(maskOf(ref.directive()), 2);
                }
            }
            for (var ref : restricted) {
                if (endsWithTailOf(column, ref)) {
                    return new AppliedMask(Mask.full(Set.of()), 2);
                }
            }
            return null;
        }

        /** Whether the path ends with a tail of the reference that holds two segments or more. */
        private static boolean endsWithTailOf(String path, String ref) {
            int from = ref.lastIndexOf('.');
            while (from > 0) {
                int dot = ref.lastIndexOf('.', from - 1);
                if (path.endsWith("." + ref.substring(dot + 1))) {
                    return true;
                }
                from = dot;
            }
            return false;
        }

        private static Mask maskOf(ColumnMaskDirective directive) {
            return new Mask(directive.strategy(), directive.params(),
                    directive.policyId() == null ? Set.of() : Set.of(directive.policyId()));
        }

        boolean hasRuleAtOrUnder(String top) {
            var t = top.toLowerCase(Locale.ROOT);
            for (var ref : directives) {
                if (atOrUnder(ref.ref(), t)) {
                    return true;
                }
            }
            for (var ref : restricted) {
                if (atOrUnder(ref, t)) {
                    return true;
                }
            }
            return false;
        }

        /** 3 = qualified (….path), 2 = exact path, 1 = bare last-segment, 0 = no match. */
        private static int matchLevel(String ref, String path) {
            if (ref.endsWith("." + path)) {
                return 3;
            }
            if (ref.equals(path)) {
                return 2;
            }
            int dot = path.lastIndexOf('.');
            var last = dot >= 0 ? path.substring(dot + 1) : path;
            return ref.equals(last) ? 1 : 0;
        }

        private static boolean atOrUnder(String ref, String top) {
            return ref.equals(top)
                    || ref.startsWith(top + ".")
                    || ref.endsWith("." + top)
                    || ref.contains("." + top + ".");
        }

        private record DirectiveRef(String ref, ColumnMaskDirective directive) {
        }
    }
}
