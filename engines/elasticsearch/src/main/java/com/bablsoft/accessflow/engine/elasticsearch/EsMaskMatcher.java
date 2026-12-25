package com.bablsoft.accessflow.engine.elasticsearch;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.MaskingStrategy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Resolves the masking that applies to a (possibly nested) field path, extending the SQL
 * {@code ColumnMaskResolver} precedence to dot-paths: an explicit mask directive whose
 * {@code columnRef} is the exact path wins over an index-qualified form, which wins over a bare
 * last-segment match; an unmatched bare restricted-columns entry defaults to
 * {@link MaskingStrategy#FULL}. {@link #hasRuleAtOrUnder(String)} lights up a top-level column's
 * restricted flag when only a nested field under it is masked.
 *
 * <p>A rule on a field covers everything under it: the leaves of an object, and the sub-fields of
 * a multi-field ({@code ssn.keyword}), which hold the same value indexed another way. A document
 * may spell a nested field as one dotted key, so the path is matched from its first segment
 * outwards and the outermost rule wins, as it does when the mapper walks nested objects.
 */
final class EsMaskMatcher {

    record AppliedMask(MaskingStrategy strategy, Map<String, String> params, UUID policyId) {
    }

    private final List<DirectiveRef> directives = new ArrayList<>();
    private final List<String> restricted = new ArrayList<>();

    EsMaskMatcher(List<String> restrictedColumns, List<ColumnMaskDirective> columnMasks) {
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

    boolean hasRules() {
        return !directives.isEmpty() || !restricted.isEmpty();
    }

    /** Every policy behind a rule, for a value that may come from any masked field. */
    Set<UUID> allPolicyIds() {
        var ids = new LinkedHashSet<UUID>();
        for (var ref : directives) {
            if (ref.directive().policyId() != null) {
                ids.add(ref.directive().policyId());
            }
        }
        return ids;
    }

    AppliedMask maskForPath(String path) {
        var column = path.toLowerCase(Locale.ROOT);
        for (int end = column.indexOf('.'); end >= 0; end = column.indexOf('.', end + 1)) {
            var mask = maskForExactPath(column.substring(0, end));
            if (mask != null) {
                return mask;
            }
        }
        return maskForExactPath(column);
    }

    private AppliedMask maskForExactPath(String column) {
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
            return new AppliedMask(best.strategy(), best.params(), best.policyId());
        }
        for (var ref : restricted) {
            if (matchLevel(ref, column) > 0) {
                return new AppliedMask(MaskingStrategy.FULL, Map.of(), null);
            }
        }
        return null;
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

    /**
     * The policies of the masked fields among a set of field names, or {@code null} when none of
     * them is masked. A restricted-columns entry has no policy, so the answer may be an empty set.
     */
    Set<UUID> policiesRead(Collection<String> names) {
        var ids = new LinkedHashSet<UUID>();
        boolean read = false;
        for (var name : names) {
            var mask = name.isBlank() ? null : maskForPath(name.trim());
            if (mask != null) {
                read = true;
                if (mask.policyId() != null) {
                    ids.add(mask.policyId());
                }
            }
        }
        return read ? ids : null;
    }

    /** 3 = exact path, 2 = index-qualified (…​.path), 1 = bare last-segment, 0 = no match. */
    private static int matchLevel(String ref, String path) {
        if (ref.equals(path)) {
            return 3;
        }
        if (ref.endsWith("." + path)) {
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
