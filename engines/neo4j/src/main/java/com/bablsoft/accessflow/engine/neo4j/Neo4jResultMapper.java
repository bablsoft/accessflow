package com.bablsoft.accessflow.engine.neo4j;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.ResultColumn;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.engine.neo4j.CypherMaskAnalyzer.Taint;
import com.bablsoft.accessflow.engine.neo4j.CypherTokenizer.Token;

import java.sql.Types;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Materializes a page of Cypher result records into the engine-neutral {@link SelectExecutionResult}.
 * Columns are the {@code RETURN} keys; values are the JSON-friendly forms produced by
 * {@link Neo4jValueConverter} (nodes/relationships flattened to maps carrying {@code _labels} /
 * {@code _type} plus their properties, paths to lists, scalars verbatim). Restricted columns and
 * masking policies are applied per value via the shared {@link ColumnMasker}, <em>label-aware and
 * recursive</em>: a {@code Label.property} directive redacts the {@code property} of any returned
 * node/relationship whose labels include {@code Label} (however it is aliased), and a bare
 * {@code property} directive redacts that property anywhere it appears (nested maps/lists included).
 *
 * <p>Outside a node the labels are gone, so both kinds of directive apply: to a key of a plain map
 * ({@code properties(n)}, {@code n{.*}}), and to every scalar of a column whose name is the property
 * or reads it ({@code n.ssn}, {@code collect(n.ssn)} — Neo4j names an unaliased column by its
 * expression).
 *
 * <p>The name is one of two sources. The other is the statement, read by
 * {@link CypherMaskAnalyzer}: a property returned under another name ({@code RETURN n.ssn AS x},
 * {@code WITH n.ssn AS s … RETURN s}) keeps its policy's strategy, a value computed from one
 * ({@code toUpper(n.ssn)}, {@code count(n.ssn)}, {@code n[k]}) is {@code ***} whatever the
 * strategy, and a result whose columns cannot be lined up with the statement is {@code ***}
 * throughout. A column is masked when either source says so.
 */
class Neo4jResultMapper {

    static final String LABELS_KEY = "_labels";
    static final String TYPE_KEY = "_type";

    /** Masks by the names of the returned columns alone, for a caller that has no statement. */
    SelectExecutionResult materialize(List<String> columns, List<List<Object>> fetched, int maxRows,
                                      Duration duration, List<String> restrictedColumns,
                                      List<ColumnMaskDirective> columnMasks) {
        return materialize(columns, fetched, maxRows, duration, restrictedColumns, columnMasks, null);
    }

    /**
     * @param statement the tokens of the statement that produced the rows, as submitted (row
     *                  security adds conditions only, never a returned column)
     */
    SelectExecutionResult materialize(List<String> columns, List<List<Object>> fetched, int maxRows,
                                      Duration duration, List<String> restrictedColumns,
                                      List<ColumnMaskDirective> columnMasks, List<Token> statement) {
        boolean truncated = fetched.size() > maxRows;
        var page = truncated ? fetched.subList(0, maxRows) : fetched;
        var planner = new MaskPlanner(restrictedColumns, columnMasks);
        var appliedPolicyIds = new LinkedHashSet<UUID>();
        var restricted = new boolean[columns.size()];
        var taints = CypherMaskAnalyzer.of(statement, planner.maskedProperties()).columns(columns);
        var plans = new ArrayList<ColumnPlan>(columns.size());
        for (int i = 0; i < columns.size(); i++) {
            var plan = planner.plan(columns.get(i), taints.get(i));
            plans.add(plan);
            if (taints.get(i).masked()) {
                // The statement decides this for the column, whatever its rows hold.
                restricted[i] = true;
                appliedPolicyIds.addAll(plan.mask().policyIds());
            }
        }

        var rows = new ArrayList<List<Object>>(page.size());
        for (var fetchedRow : page) {
            var out = new ArrayList<>(columns.size());
            for (int i = 0; i < columns.size(); i++) {
                var raw = i < fetchedRow.size() ? fetchedRow.get(i) : null;
                var sink = new MaskSink();
                out.add(planner.mask(raw, plans.get(i), sink));
                if (!sink.policyIds.isEmpty() || sink.applied) {
                    restricted[i] = true;
                    appliedPolicyIds.addAll(sink.policyIds);
                }
            }
            rows.add(out);
        }

        var resultColumns = new ArrayList<ResultColumn>(columns.size());
        for (int i = 0; i < columns.size(); i++) {
            resultColumns.add(new ResultColumn(columns.get(i), Types.OTHER,
                    typeName(firstNonNull(rows, i)), restricted[i]));
        }
        return new SelectExecutionResult(resultColumns, rows, rows.size(), truncated, duration,
                Set.copyOf(appliedPolicyIds));
    }

    private static Object firstNonNull(List<List<Object>> rows, int index) {
        for (var row : rows) {
            var value = index < row.size() ? row.get(index) : null;
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static String typeName(Object value) {
        return switch (value) {
            case null -> "null";
            case String ignored -> "string";
            case Boolean ignored -> "bool";
            case Number ignored -> "number";
            case Map<?, ?> map -> map.containsKey(LABELS_KEY) ? "node"
                    : map.containsKey(TYPE_KEY) ? "relationship" : "map";
            case List<?> ignored -> "list";
            default -> "string";
        };
    }

    // ---- masking ------------------------------------------------------------------------------

    /** Collects which policy ids fired (and whether a restricted-columns mask, with no policy, fired). */
    private static final class MaskSink {
        private final Set<UUID> policyIds = new LinkedHashSet<>();
        private boolean applied;

        void record(AppliedMask mask) {
            applied = true;
            policyIds.addAll(mask.policyIds());
        }
    }

    /** A mask and the policies it stands for: several when they agree, or when none can be singled out. */
    private record AppliedMask(MaskingStrategy strategy, Map<String, String> params, Set<UUID> policyIds) {

        static AppliedMask full(Set<UUID> policyIds) {
            return new AppliedMask(MaskingStrategy.FULL, Map.of(), policyIds);
        }

        boolean sameRule(AppliedMask other) {
            return strategy == other.strategy && params.equals(other.params);
        }
    }

    /**
     * How one column is masked.
     *
     * @param mask      the mask of the column's own scalars, or {@code null} when only nodes,
     *                  relationships and map keys are masked
     * @param everyLeaf whether {@code mask} overrides the mask a map key would get, because the
     *                  value under the key was computed
     * @param wholeCell whether the cell is replaced as a whole, structure included
     */
    private record ColumnPlan(AppliedMask mask, boolean everyLeaf, boolean wholeCell) {
    }

    /**
     * Resolves the masks that apply to a returned value. Directives win over a bare restricted
     * entry (which defaults to {@link MaskingStrategy#FULL}); a label-qualified directive
     * ({@code Label.prop}) wins over a bare ({@code prop}) one.
     */
    private static final class MaskPlanner {

        /** {@code .property} or {@code .`property`} in a column name. */
        private static final Pattern PROPERTY_ACCESS = Pattern.compile(
                "\\.\\s*(?:`((?:[^`]|``)+)`|([\\p{L}_][\\p{L}\\p{N}_]*))");

        /** Label-qualified masks: lowercased label -> (lowercased property -> mask). */
        private final Map<String, Map<String, AppliedMask>> labelMasks = new LinkedHashMap<>();
        /** Bare property masks: lowercased property -> mask. */
        private final Map<String, AppliedMask> bareMasks = new LinkedHashMap<>();
        private final Set<UUID> allPolicyIds = new LinkedHashSet<>();

        MaskPlanner(List<String> restrictedColumns, List<ColumnMaskDirective> columnMasks) {
            if (columnMasks != null) {
                for (var directive : columnMasks) {
                    if (directive != null && directive.columnRef() != null && !directive.columnRef().isBlank()) {
                        var ids = directive.policyId() == null ? Set.<UUID>of() : Set.of(directive.policyId());
                        allPolicyIds.addAll(ids);
                        register(directive.columnRef(), new AppliedMask(directive.strategy(),
                                directive.params(), ids), true);
                    }
                }
            }
            if (restrictedColumns != null) {
                for (var entry : restrictedColumns) {
                    if (entry != null && !entry.isBlank()) {
                        register(entry, AppliedMask.full(Set.of()), false);
                    }
                }
            }
        }

        private void register(String ref, AppliedMask mask, boolean fromDirective) {
            var segments = ref.trim().toLowerCase(Locale.ROOT).split("\\.");
            var prop = segments[segments.length - 1];
            if (segments.length >= 2) {
                var label = segments[segments.length - 2];
                labelMasks.computeIfAbsent(label, k -> new LinkedHashMap<>())
                        .merge(prop, mask, (existing, incoming) -> fromDirective ? incoming : existing);
            } else {
                bareMasks.merge(prop, mask, (existing, incoming) -> fromDirective ? incoming : existing);
            }
        }

        /** The lowercased names of the properties some mask covers, under any label. */
        Set<String> maskedProperties() {
            var properties = new LinkedHashSet<>(bareMasks.keySet());
            labelMasks.values().forEach(byProp -> properties.addAll(byProp.keySet()));
            return properties;
        }

        /** Joins what the statement says a column holds with what its name says. */
        ColumnPlan plan(String columnName, Taint taint) {
            return switch (taint.level()) {
                case OPAQUE -> new ColumnPlan(AppliedMask.full(policyIds(taint)), true, true);
                case COMPUTED -> new ColumnPlan(AppliedMask.full(policyIds(taint)), true, false);
                // The policy on the property the column reads, never the one its new name may have.
                case BARE -> new ColumnPlan(anyLabelMask(taint.properties().iterator().next()), false,
                        false);
                case NONE -> new ColumnPlan(columnLevelMask(columnName), false, false);
            };
        }

        private Set<UUID> policyIds(Taint taint) {
            if (taint.anyProperty()) {
                return Set.copyOf(allPolicyIds);
            }
            var ids = new LinkedHashSet<UUID>();
            for (var property : taint.properties()) {
                var mask = anyLabelMask(property);
                if (mask != null) {
                    ids.addAll(mask.policyIds());
                }
            }
            return ids;
        }

        Object mask(Object value, ColumnPlan plan, MaskSink sink) {
            if (!plan.wholeCell()) {
                return mask(value, plan.mask(), plan.everyLeaf(), sink);
            }
            if (value == null) {
                return null;
            }
            sink.record(plan.mask());
            return ColumnMasker.FULL_MASK;
        }

        /**
         * Masks one returned value. {@code columnMask} is the mask of a column that reads a masked
         * property; it reaches every scalar of the value except those inside a node or relationship,
         * which is masked by its own labels.
         */
        private Object mask(Object value, AppliedMask columnMask, boolean everyLeaf, MaskSink sink) {
            return switch (value) {
                case null -> null;
                case Neo4jValueConverter.Entity entity -> maskEntity(entity, sink);
                case Map<?, ?> map -> maskMap(map, columnMask, everyLeaf, sink);
                case List<?> list -> maskList(list, columnMask, everyLeaf, sink);
                default -> columnMask == null ? value : applyScalar(value, columnMask, sink);
            };
        }

        /**
         * The mask of a column whose name is a masked property or reads one: Neo4j names an
         * unaliased column by its expression ({@code n.ssn}, {@code collect(n.ssn)}). The labels are
         * not known here, so a label-qualified directive counts whatever its label.
         */
        AppliedMask columnLevelMask(String columnName) {
            var mask = anyLabelMask(columnName.toLowerCase(Locale.ROOT));
            var accesses = PROPERTY_ACCESS.matcher(columnName);
            while (mask == null && accesses.find()) {
                var property = accesses.group(1) != null
                        ? accesses.group(1).replace("``", "`") : accesses.group(2);
                mask = anyLabelMask(property.toLowerCase(Locale.ROOT));
            }
            return mask;
        }

        /**
         * The mask of a property whose label is not known. Label-qualified masks come first; where
         * two labels mask the property differently, neither strategy can be shown to be the right
         * one, so the value is hidden.
         */
        private AppliedMask anyLabelMask(String property) {
            AppliedMask found = null;
            boolean agree = true;
            var ids = new LinkedHashSet<UUID>();
            for (var byProp : labelMasks.values()) {
                var mask = byProp.get(property);
                if (mask != null) {
                    agree &= found == null || found.sameRule(mask);
                    found = mask;
                    ids.addAll(mask.policyIds());
                }
            }
            if (found == null) {
                return bareMasks.get(property);
            }
            return agree ? new AppliedMask(found.strategy(), found.params(), ids) : AppliedMask.full(ids);
        }

        private Object maskEntity(Neo4jValueConverter.Entity entity, MaskSink sink) {
            var out = new LinkedHashMap<String, Object>();
            for (var entry : entity.fields().entrySet()) {
                var mask = propertyMask(entity.labels(), entry.getKey().toLowerCase(Locale.ROOT));
                out.put(entry.getKey(), mask != null ? applyValue(entry.getValue(), mask, sink)
                        : mask(entry.getValue(), null, false, sink));
            }
            return out;
        }

        /** A plain map says nothing about whose properties it holds, so any label's mask applies. */
        private Object maskMap(Map<?, ?> map, AppliedMask columnMask, boolean everyLeaf, MaskSink sink) {
            var out = new LinkedHashMap<String, Object>();
            for (var entry : map.entrySet()) {
                var key = String.valueOf(entry.getKey());
                var mask = everyLeaf ? null : anyLabelMask(key.toLowerCase(Locale.ROOT));
                out.put(key, mask != null ? applyValue(entry.getValue(), mask, sink)
                        : mask(entry.getValue(), columnMask, everyLeaf, sink));
            }
            return out;
        }

        private Object maskList(List<?> list, AppliedMask columnMask, boolean everyLeaf, MaskSink sink) {
            var out = new ArrayList<>(list.size());
            for (var element : list) {
                out.add(mask(element, columnMask, everyLeaf, sink));
            }
            return out;
        }

        /** The mask for a property of a node or relationship: a label-qualified one wins over a bare one. */
        private AppliedMask propertyMask(Set<String> labels, String property) {
            for (var label : labels) {
                var byProp = labelMasks.get(label);
                if (byProp != null && byProp.containsKey(property)) {
                    return byProp.get(property);
                }
            }
            return bareMasks.get(property);
        }

        /** Mask a property value: recurse structures (FULL collapses them) and mask scalar leaves. */
        private Object applyValue(Object value, AppliedMask mask, MaskSink sink) {
            sink.record(mask);
            if (mask.strategy() == MaskingStrategy.FULL) {
                return ColumnMasker.FULL_MASK;
            }
            if (value instanceof Map<?, ?> map) {
                var out = new LinkedHashMap<String, Object>();
                for (var entry : map.entrySet()) {
                    out.put(String.valueOf(entry.getKey()), applyValue(entry.getValue(), mask, sink));
                }
                return out;
            }
            if (value instanceof List<?> list) {
                var out = new ArrayList<>(list.size());
                for (var element : list) {
                    out.add(applyValue(element, mask, sink));
                }
                return out;
            }
            if (value instanceof Neo4jValueConverter.Entity) {
                return ColumnMasker.FULL_MASK; // a strategy reads one scalar, not a node under a masked key
            }
            return value == null ? null : ColumnMasker.apply(mask.strategy(), String.valueOf(value),
                    mask.params());
        }

        private Object applyScalar(Object value, AppliedMask mask, MaskSink sink) {
            sink.record(mask);
            if (mask.strategy() == MaskingStrategy.FULL) {
                return ColumnMasker.FULL_MASK;
            }
            return ColumnMasker.apply(mask.strategy(), String.valueOf(value), mask.params());
        }
    }
}
