package com.bablsoft.accessflow.engine.databricks;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.ResultColumn;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;

import java.math.BigDecimal;
import java.sql.Types;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Materializes an inline Statement Execution API result into the engine-neutral
 * {@link SelectExecutionResult}. Columns come from the manifest schema (name + Databricks
 * {@code type_name}, with a best-effort {@code java.sql.Types} mapping); the {@code JSON_ARRAY}
 * wire format delivers every value as string-or-null, so values are converted best-effort by the
 * column's type name ({@code BOOLEAN} → {@link Boolean}, integral types → {@link Long},
 * fractional/decimal types → {@link BigDecimal}; anything unconvertible stays the raw string).
 * Truncation is flagged when the page exceeds {@code maxRows} (the {@code maxRows + 1} sentinel
 * row is dropped) or when the statement result was already cut short, and reported as
 * {@code truncatedReason} — {@code BYTE_LIMIT} when the engine's {@code max-result-bytes} backstop
 * stopped the chunk stream (AF-633), {@code ROW_LIMIT} otherwise.
 * Masking is applied post-fetch from two sources, and a column is masked when either says so.
 * The statement, as {@link DatabricksMaskScan} read it: a result column that is a masked column
 * under another name takes that column's mask — {@code ssn AS phone} never the looser one
 * configured for {@code phone} — and one computed from a masked column is masked
 * {@link MaskingStrategy#FULL}. And the column's own name, with flat, case-insensitive matching (a
 * qualified directive ref matches by its last segment): a restricted column without a directive
 * collapses to {@link MaskingStrategy#FULL}, directives apply through the shared
 * {@link ColumnMasker}, and masked columns are flagged on their {@link ResultColumn}. Also extracts the
 * {@code num_affected_rows} count Databricks returns as a one-row result for DML statements.
 *
 * <p>A reference may also go on into the column's value: an earlier segment that equals the
 * column's name makes the rest of the reference a path to a field of the value the column holds
 * ({@code users.profile.ssn} on a column named {@code profile}), which
 * {@link DatabricksJsonPathMasker} follows and masks, leaving the rest of the value as it is.
 * Nothing in a reference says whether {@code profile} is a table or a column, so both readings are
 * masked. A column whose own name is masked is masked whole and its paths are not looked at. A
 * column reached only through a path is reported as masked, and its policy as applied, when a
 * value in the result was changed.
 */
class DatabricksResultMapper {

    private static final String AFFECTED_ROWS_COLUMN = "num_affected_rows";

    SelectExecutionResult materialize(DatabricksStatementClient.StatementResult result,
                                      int maxRows, Duration duration,
                                      List<String> restrictedColumns,
                                      List<ColumnMaskDirective> columnMasks) {
        return materialize(result, maxRows, duration, restrictedColumns, columnMasks,
                DatabricksMaskScan.Plan.NONE);
    }

    SelectExecutionResult materialize(DatabricksStatementClient.StatementResult result,
                                      int maxRows, Duration duration,
                                      List<String> restrictedColumns,
                                      List<ColumnMaskDirective> columnMasks,
                                      DatabricksMaskScan.Plan plan) {
        boolean truncated = result.rows().size() > maxRows || result.truncated();
        var page = result.rows().size() > maxRows ? result.rows().subList(0, maxRows)
                : result.rows();
        String truncatedReason = truncatedReason(result.truncation(), truncated);

        int columnCount = result.columns().size();
        var labels = new ArrayList<String>(columnCount);
        for (var column : result.columns()) {
            labels.add(column.name());
        }
        var verdicts = plan.resolve(labels);
        var plans = new ArrayList<ColumnPlan>(columnCount);
        var sourcePolicyIds = new ArrayList<Set<UUID>>(columnCount);
        var appliedPolicyIds = new LinkedHashSet<UUID>();
        var masked = new boolean[columnCount];
        for (int i = 0; i < columnCount; i++) {
            var verdict = verdicts.get(i);
            var sources = new LinkedHashSet<UUID>();
            ColumnPlan columnPlan;
            if (verdict == null) {
                columnPlan = planFor(labels.get(i), restrictedColumns, columnMasks);
            } else {
                // The statement decides: the mask of the column it carries, or a full mask.
                var carried = verdict.computed()
                        ? null
                        : planFor(verdict.carried(), restrictedColumns, columnMasks);
                columnPlan = carried == null ? ColumnPlan.FULL_COLUMN : carried;
                for (var source : verdict.sources()) {
                    var policy = planFor(source, restrictedColumns, columnMasks);
                    if (policy != null) {
                        sources.addAll(policy.policyIds());
                    }
                }
            }
            plans.add(columnPlan);
            sourcePolicyIds.add(sources);
            if (columnPlan != null && columnPlan.whole() != null) {
                masked[i] = true;
                appliedPolicyIds.addAll(columnPlan.policyIds());
                appliedPolicyIds.addAll(sources);
            }
        }

        var rows = new ArrayList<List<Object>>(page.size());
        for (var raw : page) {
            var out = new ArrayList<>(columnCount);
            for (int i = 0; i < columnCount; i++) {
                var value = i < raw.size() ? raw.get(i) : null;
                var columnPlan = plans.get(i);
                if (columnPlan != null && columnPlan.whole() != null) {
                    out.add(ColumnMasker.apply(columnPlan.whole().strategy(), value,
                            columnPlan.whole().params()));
                    continue;
                }
                var text = value;
                if (columnPlan != null && text != null) {
                    for (var path : columnPlan.paths()) {
                        var after = maskPath(text, path,
                                result.columns().get(i).typeName());
                        if (!after.equals(text)) {
                            // The policy of a path is applied where the path led to a value.
                            masked[i] = true;
                            appliedPolicyIds.addAll(sourcePolicyIds.get(i));
                            if (path.mask().policyId() != null) {
                                appliedPolicyIds.add(path.mask().policyId());
                            }
                            text = after;
                        }
                    }
                }
                // A value a path changed is the masked text; any other is converted as usual.
                out.add(!Objects.equals(text, value)
                        ? text : convert(value, result.columns().get(i).typeName()));
            }
            rows.add(out);
        }
        var columns = new ArrayList<ResultColumn>(columnCount);
        for (int i = 0; i < columnCount; i++) {
            var column = result.columns().get(i);
            columns.add(new ResultColumn(column.name(), sqlType(column.typeName()),
                    column.typeName(), masked[i]));
        }
        return new SelectExecutionResult(columns, rows, rows.size(), truncated, duration,
                Set.copyOf(appliedPolicyIds), Set.of(), truncatedReason);
    }

    /**
     * Why the result was cut short, in the host's vocabulary: the engine's byte backstop wins over
     * a row cut, and an untruncated result reports nothing.
     */
    private static String truncatedReason(DatabricksStatementClient.Truncation truncation,
                                          boolean truncated) {
        if (truncation == DatabricksStatementClient.Truncation.BYTE_LIMIT) {
            return SelectExecutionResult.TRUNCATED_BYTE_LIMIT;
        }
        return truncated ? SelectExecutionResult.TRUNCATED_ROW_LIMIT : null;
    }

    /** The {@code num_affected_rows} value of a DML result, or 0 when the shape is absent. */
    long affectedRows(DatabricksStatementClient.StatementResult result) {
        for (int i = 0; i < result.columns().size(); i++) {
            if (AFFECTED_ROWS_COLUMN.equalsIgnoreCase(result.columns().get(i).name())) {
                for (var row : result.rows()) {
                    var value = i < row.size() ? row.get(i) : null;
                    if (value != null) {
                        try {
                            return Long.parseLong(value.strip());
                        } catch (NumberFormatException e) {
                            return 0;
                        }
                    }
                }
            }
        }
        return 0;
    }

    // ---- value conversion ------------------------------------------------------------------------

    /** Best-effort typed value from the JSON_ARRAY string form; falls back to the raw string. */
    static Object convert(String raw, String typeName) {
        if (raw == null) {
            return null;
        }
        return switch (baseType(typeName)) {
            case "BOOLEAN" -> "true".equalsIgnoreCase(raw) || "false".equalsIgnoreCase(raw)
                    ? Boolean.valueOf(raw) : raw;
            case "TINYINT", "SMALLINT", "INT", "INTEGER", "BIGINT", "LONG" -> parseLong(raw);
            case "FLOAT", "REAL", "DOUBLE", "DECIMAL", "NUMERIC" -> parseDecimal(raw);
            default -> raw;
        };
    }

    private static Object parseLong(String raw) {
        try {
            return Long.valueOf(raw.strip());
        } catch (NumberFormatException e) {
            return raw;
        }
    }

    private static Object parseDecimal(String raw) {
        try {
            return new BigDecimal(raw.strip());
        } catch (NumberFormatException e) {
            return raw;
        }
    }

    // ---- type mapping ------------------------------------------------------------------------------

    /** Best-effort {@code java.sql.Types} constant for a Databricks manifest type name. */
    static int sqlType(String typeName) {
        return switch (baseType(typeName)) {
            case "BOOLEAN" -> Types.BOOLEAN;
            case "TINYINT" -> Types.TINYINT;
            case "SMALLINT" -> Types.SMALLINT;
            case "INT", "INTEGER" -> Types.INTEGER;
            case "BIGINT", "LONG" -> Types.BIGINT;
            case "FLOAT", "REAL" -> Types.FLOAT;
            case "DOUBLE" -> Types.DOUBLE;
            case "DECIMAL", "NUMERIC" -> Types.DECIMAL;
            case "STRING", "CHAR", "VARCHAR" -> Types.VARCHAR;
            case "DATE" -> Types.DATE;
            case "TIMESTAMP", "TIMESTAMP_NTZ" -> Types.TIMESTAMP;
            case "BINARY" -> Types.BINARY;
            case "INTERVAL" -> Types.OTHER;
            case "ARRAY", "MAP", "STRUCT", "VARIANT" -> Types.OTHER;
            case "NULL", "VOID" -> Types.NULL;
            default -> Types.OTHER;
        };
    }

    /** {@code DECIMAL(10,2)} → {@code DECIMAL}; {@code ARRAY<INT>} → {@code ARRAY}. */
    private static String baseType(String typeName) {
        if (typeName == null) {
            return "";
        }
        var upper = typeName.strip().toUpperCase(Locale.ROOT);
        for (int i = 0; i < upper.length(); i++) {
            char c = upper.charAt(i);
            if (c == '(' || c == '<' || c == ' ') {
                return upper.substring(0, i);
            }
        }
        return upper;
    }

    // ---- masking ------------------------------------------------------------------------------------

    private record AppliedMask(MaskingStrategy strategy, Map<String, String> params,
                               UUID policyId) {
    }

    private static final AppliedMask FULL = new AppliedMask(MaskingStrategy.FULL, Map.of(), null);

    /** A mask on the field of a column's value that {@code path} leads to. */
    private record PathMask(List<String> path, AppliedMask mask) {
    }

    /** What masks a result column: its own mask, or masks on fields inside its value. */
    private record ColumnPlan(AppliedMask whole, List<PathMask> paths) {

        static final ColumnPlan FULL_COLUMN = new ColumnPlan(FULL, List.of());

        Set<UUID> policyIds() {
            var ids = new LinkedHashSet<UUID>();
            if (whole != null && whole.policyId() != null) {
                ids.add(whole.policyId());
            }
            for (var path : paths) {
                if (path.mask().policyId() != null) {
                    ids.add(path.mask().policyId());
                }
            }
            return ids;
        }
    }

    /**
     * The value with the field {@code path} leads to masked; equal to {@code text} when the path
     * leads nowhere in it. The {@code JSON_ARRAY} format delivers a {@code STRUCT}, {@code MAP},
     * {@code ARRAY} or {@code VARIANT} as text; a value of the first three that opens no JSON
     * document is in a form the path cannot be followed through, and is masked whole.
     */
    private static String maskPath(String text, PathMask path, String typeName) {
        var base = baseType(typeName);
        boolean holdsFields = base.equals("STRUCT") || base.equals("MAP") || base.equals("ARRAY");
        var stripped = text.strip();
        if (holdsFields && !stripped.startsWith("{") && !stripped.startsWith("[")) {
            return ColumnMasker.FULL_MASK;
        }
        return DatabricksJsonPathMasker.mask(text, path.path(), path.mask().strategy(),
                path.mask().params());
    }

    /**
     * The plan for a result column, if any. A reference whose last segment is the column masks it
     * whole, matched without case: an explicit directive wins over a bare restricted-column entry,
     * which defaults to FULL. Failing that, every reference with an earlier segment equal to the
     * column masks the field its remaining segments lead to.
     */
    private static ColumnPlan planFor(String name, List<String> restrictedColumns,
                                      List<ColumnMaskDirective> columnMasks) {
        if (name == null) {
            return null;
        }
        var column = name.toLowerCase(Locale.ROOT);
        var paths = new ArrayList<PathMask>();
        if (columnMasks != null) {
            for (var directive : columnMasks) {
                if (directive == null) {
                    continue;
                }
                var mask = new AppliedMask(directive.strategy(), directive.params(),
                        directive.policyId());
                if (addPaths(directive.columnRef(), column, mask, paths)) {
                    return new ColumnPlan(mask, List.of());
                }
            }
        }
        if (restrictedColumns != null) {
            for (var restricted : restrictedColumns) {
                if (addPaths(restricted, column, FULL, paths)) {
                    return ColumnPlan.FULL_COLUMN;
                }
            }
        }
        return paths.isEmpty() ? null : new ColumnPlan(null, List.copyOf(paths));
    }

    /**
     * Whether {@code ref} names {@code column} itself. Otherwise adds to {@code paths} the field
     * the reference leads to below each earlier segment that equals the column.
     */
    private static boolean addPaths(String ref, String column, AppliedMask mask,
                                    List<PathMask> paths) {
        if (ref == null || ref.isBlank()) {
            return false;
        }
        var segments = List.of(ref.strip().toLowerCase(Locale.ROOT)
                .replace("\"", "").replace("`", "").split("\\."));
        int last = segments.size() - 1;
        if (last < 0) {
            return false;
        }
        if (segments.get(last).equals(column)) {
            return true;
        }
        for (int i = 0; i < last; i++) {
            if (segments.get(i).equals(column)) {
                paths.add(new PathMask(segments.subList(i + 1, segments.size()), mask));
            }
        }
        return false;
    }
}
