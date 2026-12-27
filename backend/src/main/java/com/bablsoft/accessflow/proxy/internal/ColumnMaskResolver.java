package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.ColumnRefKeys;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.ColumnMaskDirective;

import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Maps each JDBC result-set column index onto the masking that applies to it. A column is masked
 * when either of two sources says so.
 *
 * <p><b>The statement</b> ({@link StatementMaskPlan}): the masks that reach the column through the
 * select item it came from, whatever the item is called. A computed value, or one that may be any
 * of several columns, is rendered as {@code "***"}; a bare column takes the strategy of the most
 * specific policy on the column it reads.
 *
 * <p><b>Result-set metadata</b>, matched against the column's own schema, table and label:
 *
 * <ol>
 *   <li>Exact {@code schema.table.column} (case-insensitive) when the driver supplies both.</li>
 *   <li>{@code table.column} when only the table is available.</li>
 *   <li>Bare {@code column}, by the output label.</li>
 * </ol>
 *
 * <p>This is what masks the columns a {@code *} expands to, which the statement does not name. For
 * a bare-column select item its strategy is used only when the label is that column's own name: a
 * label can be chosen by the submitter, and {@code ssn AS phone} must not get the strategy
 * configured for {@code phone}.
 *
 * <p>Explicit {@link ColumnMaskDirective}s (from masking policies) take precedence over a bare
 * {@code restricted_columns} entry, which defaults to {@link MaskingStrategy#FULL} ({@code "***"})
 * — preserving today's behaviour for columns with no policy. Among multiple matching directives the
 * most specific level wins; ties resolve to declaration order.
 */
final class ColumnMaskResolver {

    record AppliedMask(MaskingStrategy strategy, Map<String, String> params, UUID policyId) {
    }

    private final AppliedMask[] masks;
    private final Set<UUID> appliedPolicyIds;

    private ColumnMaskResolver(AppliedMask[] masks, Set<UUID> appliedPolicyIds) {
        this.masks = masks;
        this.appliedPolicyIds = appliedPolicyIds;
    }

    static ColumnMaskResolver build(ResultSetMetaData metadata, List<String> restrictedColumns,
                                    List<ColumnMaskDirective> columnMasks) throws SQLException {
        return build(metadata, restrictedColumns, columnMasks, StatementMaskPlan.NONE);
    }

    static ColumnMaskResolver build(ResultSetMetaData metadata, List<String> restrictedColumns,
                                    List<ColumnMaskDirective> columnMasks, StatementMaskPlan plan)
            throws SQLException {
        int columnCount = metadata.getColumnCount();
        var labels = new String[columnCount];
        var schemas = new String[columnCount];
        var tables = new String[columnCount];
        for (int i = 1; i <= columnCount; i++) {
            labels[i - 1] = safeLower(columnLabel(metadata, i));
            if (labels[i - 1] != null) {
                schemas[i - 1] = safeLower(metadata.getSchemaName(i));
                tables[i - 1] = safeLower(metadata.getTableName(i));
            }
        }
        return build(labels, schemas, tables, restrictedColumns, columnMasks, plan);
    }

    /**
     * For a result read back from storage, which keeps each column's label but not the schema and
     * table it came from: a policy is matched by the statement and by the label alone.
     */
    static ColumnMaskResolver build(List<String> labels, List<ColumnMaskDirective> columnMasks,
                                    StatementMaskPlan plan) {
        var lowered = new String[labels.size()];
        for (int i = 0; i < lowered.length; i++) {
            lowered[i] = safeLower(labels.get(i));
        }
        return build(lowered, new String[lowered.length], new String[lowered.length], List.of(),
                columnMasks, plan);
    }

    private static ColumnMaskResolver build(String[] labels, String[] schemas, String[] tables,
                                            List<String> restrictedColumns,
                                            List<ColumnMaskDirective> columnMasks,
                                            StatementMaskPlan plan) {
        int columnCount = labels.length;
        var masks = new AppliedMask[columnCount];
        var appliedPolicyIds = new LinkedHashSet<UUID>();

        var directiveRefs = parseDirectives(columnMasks);
        var restrictedRefs = parseRestricted(restrictedColumns);
        var taints = plan.resolve(labels);

        for (int i = 0; i < columnCount; i++) {
            var column = labels[i];
            AppliedMask byMetadata = null;
            if (column != null) {
                var directive = bestDirective(directiveRefs, schemas[i], tables[i], column);
                if (directive != null) {
                    byMetadata = new AppliedMask(directive.strategy(), directive.params(),
                            directive.policyId());
                } else if (matchesAny(restrictedRefs, schemas[i], tables[i], column)) {
                    byMetadata = new AppliedMask(MaskingStrategy.FULL, Map.of(), null);
                }
            }
            var taint = taints[i];
            if (taint.isEmpty()) {
                masks[i] = byMetadata;
            } else {
                masks[i] = byStatement(taint, column, byMetadata, appliedPolicyIds);
            }
            if (masks[i] != null && masks[i].policyId() != null) {
                appliedPolicyIds.add(masks[i].policyId());
            }
        }
        return new ColumnMaskResolver(masks, Set.copyOf(appliedPolicyIds));
    }

    /**
     * The mask for a column the statement says a masked column reaches. Anything but one bare
     * column is {@code "***"}: a strategy that keeps part of a value cannot be applied to a value
     * computed from it without showing what it hides.
     */
    private static AppliedMask byStatement(StatementMaskAnalyzer.Taint taint, String label,
                                           AppliedMask byMetadata, Set<UUID> appliedPolicyIds) {
        var sources = new LinkedHashSet<String>();
        taint.masks().forEach(mask -> sources.add(mask.keys().bare()));
        if (!taint.derived() && sources.size() == 1) {
            if (byMetadata != null && sources.iterator().next().equals(label)) {
                return byMetadata;
            }
            var directive = mostSpecific(taint);
            if (directive != null) {
                return new AppliedMask(directive.strategy(), directive.params(),
                        directive.policyId());
            }
        }
        for (var mask : taint.masks()) {
            if (mask.directive() != null && mask.directive().policyId() != null) {
                appliedPolicyIds.add(mask.directive().policyId());
            }
        }
        return new AppliedMask(MaskingStrategy.FULL, Map.of(), null);
    }

    /**
     * The directive naming the column most precisely, or {@code null} when there is none or two
     * equally precise ones disagree — the statement cannot say which schema's table it read.
     */
    private static ColumnMaskDirective mostSpecific(StatementMaskAnalyzer.Taint taint) {
        ColumnMaskDirective best = null;
        int bestLevel = 0;
        boolean ambiguous = false;
        for (var mask : taint.masks()) {
            var directive = mask.directive();
            if (directive == null) {
                continue;
            }
            int level = mask.keys().specificity();
            if (level > bestLevel) {
                best = directive;
                bestLevel = level;
                ambiguous = false;
            } else if (level == bestLevel && (directive.strategy() != best.strategy()
                    || !directive.params().equals(best.params()))) {
                ambiguous = true;
            }
        }
        return ambiguous ? null : best;
    }

    boolean isMasked(int oneBasedIndex) {
        return masks[oneBasedIndex - 1] != null;
    }

    AppliedMask maskFor(int oneBasedIndex) {
        return masks[oneBasedIndex - 1];
    }

    Set<UUID> appliedPolicyIds() {
        return appliedPolicyIds;
    }

    private static ColumnMaskDirective bestDirective(List<DirectiveRef> directiveRefs, String schema,
                                                     String table, String column) {
        ColumnMaskDirective best = null;
        int bestLevel = 0;
        for (var ref : directiveRefs) {
            int level = ref.keys().matchLevel(schema, table, column);
            if (level > bestLevel) {
                bestLevel = level;
                best = ref.directive();
            }
        }
        return best;
    }

    private static boolean matchesAny(List<ColumnRefKeys> refs, String schema, String table,
                                      String column) {
        for (var ref : refs) {
            if (ref.matchLevel(schema, table, column) > 0) {
                return true;
            }
        }
        return false;
    }

    private static List<DirectiveRef> parseDirectives(List<ColumnMaskDirective> directives) {
        if (directives == null || directives.isEmpty()) {
            return List.of();
        }
        var parsed = new java.util.ArrayList<DirectiveRef>(directives.size());
        for (var directive : directives) {
            if (directive == null || directive.columnRef() == null
                    || directive.columnRef().isBlank()) {
                continue;
            }
            parsed.add(new DirectiveRef(ColumnRefKeys.parse(directive.columnRef()), directive));
        }
        return parsed;
    }

    private static List<ColumnRefKeys> parseRestricted(List<String> restrictedColumns) {
        if (restrictedColumns == null || restrictedColumns.isEmpty()) {
            return List.of();
        }
        var parsed = new java.util.ArrayList<ColumnRefKeys>(restrictedColumns.size());
        for (var entry : restrictedColumns) {
            if (entry == null || entry.isBlank()) {
                continue;
            }
            parsed.add(ColumnRefKeys.parse(entry));
        }
        return parsed;
    }

    private record DirectiveRef(ColumnRefKeys keys, ColumnMaskDirective directive) {
    }

    private static String safeLower(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.toLowerCase(Locale.ROOT);
    }

    private static String columnLabel(ResultSetMetaData metadata, int index) throws SQLException {
        var label = metadata.getColumnLabel(index);
        if (label == null || label.isBlank()) {
            label = metadata.getColumnName(index);
        }
        return label;
    }
}
