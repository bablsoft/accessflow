package com.bablsoft.accessflow.engine.snowflake;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.ResultColumn;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Materializes a JDBC {@link ResultSet} into the engine-neutral {@link SelectExecutionResult}.
 * Columns come from {@link java.sql.ResultSetMetaData} (label, JDBC type, type name); rows are
 * read up to {@code maxRows}, with a {@code maxRows + 1}-th row acting as the truncation sentinel
 * (the executor sets {@code setMaxRows(maxRows + 1)} driver-side). Restricted columns and masking
 * policies are applied per value via the shared {@link ColumnMasker}, from two sources, and a
 * column is masked when either says so. The statement, as {@link SnowflakeMaskScan} read it: a
 * result column that is a masked column under another name takes that column's mask —
 * {@code ssn AS phone} never the looser one configured for {@code phone} — and one computed from a
 * masked column is masked {@link MaskingStrategy#FULL}. And the label: a directive's
 * {@code columnRef} matches a result column when its last dot-segment equals the column label
 * case-insensitively (Snowflake folds unquoted identifiers to uppercase, so a policy written as
 * {@code users.email} matches the {@code EMAIL} label); a restricted column without an explicit
 * directive is masked {@link MaskingStrategy#FULL}. NULL cells pass through unmasked.
 *
 * <p>A reference may also go on into the column's value: an earlier segment that equals the label
 * makes the rest of the reference a path to a field of the document the column holds
 * ({@code users.profile.ssn} on a column labelled {@code PROFILE}), which
 * {@link SnowflakeJsonPathMasker} follows and masks, leaving the rest of the document as it is.
 * Nothing in a reference says whether {@code profile} is a table or a column, so both readings are
 * masked. A column whose own name is masked is masked whole and its paths are not looked at. A
 * column reached only through a path is reported as masked, and its policy as applied, when a
 * value in the result was changed.
 */
class SnowflakeResultMapper {

    private static final AppliedMask FULL = new AppliedMask(MaskingStrategy.FULL, Map.of(), null);

    private record AppliedMask(MaskingStrategy strategy, Map<String, String> params, UUID policyId) {
    }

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

    SelectExecutionResult materialize(ResultSet resultSet, int maxRows, Instant start, Clock clock,
                                      List<String> restrictedColumns,
                                      List<ColumnMaskDirective> columnMasks) throws SQLException {
        return materialize(resultSet, maxRows, start, clock, restrictedColumns, columnMasks,
                SnowflakeMaskScan.Plan.NONE);
    }

    SelectExecutionResult materialize(ResultSet resultSet, int maxRows, Instant start, Clock clock,
                                      List<String> restrictedColumns,
                                      List<ColumnMaskDirective> columnMasks,
                                      SnowflakeMaskScan.Plan plan) throws SQLException {
        var metaData = resultSet.getMetaData();
        int columnCount = metaData.getColumnCount();
        var labels = new ArrayList<String>(columnCount);
        for (int i = 1; i <= columnCount; i++) {
            // Where a label may be a masked value, the column goes by its position instead.
            labels.add(plan.hideLabels() ? "COLUMN_" + i : metaData.getColumnLabel(i));
        }
        var verdicts = plan.resolve(labels);
        var plans = new ArrayList<ColumnPlan>(columnCount);
        var sourcePolicyIds = new ArrayList<Set<UUID>>(columnCount);
        var types = new int[columnCount];
        var typeNames = new String[columnCount];
        for (int i = 1; i <= columnCount; i++) {
            var verdict = verdicts.get(i - 1);
            var sources = new LinkedHashSet<UUID>();
            ColumnPlan columnPlan;
            if (verdict == null) {
                columnPlan = planFor(labels.get(i - 1), restrictedColumns, columnMasks);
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
            types[i - 1] = metaData.getColumnType(i);
            typeNames[i - 1] = metaData.getColumnTypeName(i);
        }
        var maskPolicyIds = new LinkedHashSet<UUID>();
        var masked = new boolean[columnCount];
        for (int i = 0; i < columnCount; i++) {
            var columnPlan = plans.get(i);
            if (columnPlan != null && columnPlan.whole() != null) {
                masked[i] = true;
                maskPolicyIds.addAll(columnPlan.policyIds());
                maskPolicyIds.addAll(sourcePolicyIds.get(i));
            }
        }
        var rows = new ArrayList<List<Object>>();
        boolean truncated = false;
        while (resultSet.next()) {
            if (rows.size() == maxRows) {
                truncated = true;
                break;
            }
            var row = new ArrayList<>(columnCount);
            for (int i = 1; i <= columnCount; i++) {
                var value = resultSet.getObject(i);
                var columnPlan = plans.get(i - 1);
                if (columnPlan == null || columnPlan.whole() != null) {
                    row.add(maskValue(value, columnPlan == null ? null : columnPlan.whole()));
                    continue;
                }
                var result = value;
                for (var path : columnPlan.paths()) {
                    var before = result;
                    result = maskPath(result, path, typeNames[i - 1]);
                    if (result != before) {
                        // The policy of a path is applied where the path led to a value.
                        masked[i - 1] = true;
                        maskPolicyIds.addAll(sourcePolicyIds.get(i - 1));
                        if (path.mask().policyId() != null) {
                            maskPolicyIds.add(path.mask().policyId());
                        }
                    }
                }
                row.add(result);
            }
            rows.add(row);
        }
        var columns = new ArrayList<ResultColumn>(columnCount);
        for (int i = 0; i < columnCount; i++) {
            columns.add(new ResultColumn(labels.get(i), types[i], typeNames[i], masked[i]));
        }
        return new SelectExecutionResult(columns, rows, rows.size(), truncated,
                Duration.between(start, clock.instant()), Set.copyOf(maskPolicyIds));
    }

    private static Object maskValue(Object value, AppliedMask mask) {
        if (mask == null || value == null) {
            return value;
        }
        return ColumnMasker.apply(mask.strategy(), String.valueOf(value), mask.params());
    }

    /**
     * The value with the field {@code path} leads to masked; the same object when the path leads
     * nowhere in it. Snowflake returns a semi-structured value as JSON text. A value the path
     * cannot be followed through is masked whole: one that is neither text nor a plain scalar,
     * the text of an {@code OBJECT} or {@code ARRAY} column that opens no JSON document, and a
     * {@code VARIANT} that prints as markup ({@code PARSE_XML}).
     */
    private static Object maskPath(Object value, PathMask path, String typeName) {
        if (value == null || value instanceof Number || value instanceof Boolean
                || value instanceof Date || value instanceof TemporalAccessor
                || value instanceof byte[]) {
            return value;
        }
        if (value instanceof String text) {
            if ((holdsFields(typeName) && !opensDocument(text))
                    || ("VARIANT".equalsIgnoreCase(typeName) && text.strip().startsWith("<"))) {
                return ColumnMasker.FULL_MASK;
            }
            var masked = SnowflakeJsonPathMasker.mask(text, path.path(), path.mask().strategy(),
                    path.mask().params());
            return masked.equals(text) ? value : masked;
        }
        return ColumnMasker.FULL_MASK;
    }

    /** A column type whose every value has fields or elements. */
    private static boolean holdsFields(String typeName) {
        if (typeName == null) {
            return false;
        }
        var upper = typeName.strip().toUpperCase(Locale.ROOT);
        return upper.startsWith("OBJECT") || upper.startsWith("ARRAY") || upper.startsWith("MAP");
    }

    private static boolean opensDocument(String text) {
        var stripped = text.strip();
        return stripped.startsWith("{") || stripped.startsWith("[");
    }

    /**
     * The plan for a result column, if any. A reference whose last segment is the column masks it
     * whole: an explicit directive wins over a bare restricted entry (which defaults to
     * {@link MaskingStrategy#FULL} with no policy id). Failing that, every reference with an
     * earlier segment equal to the column masks the field its remaining segments lead to.
     */
    private static ColumnPlan planFor(String label, List<String> restrictedColumns,
                                      List<ColumnMaskDirective> columnMasks) {
        if (label == null) {
            return null;
        }
        var column = label.toLowerCase(Locale.ROOT);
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
            for (var entry : restrictedColumns) {
                if (addPaths(entry, column, FULL, paths)) {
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
