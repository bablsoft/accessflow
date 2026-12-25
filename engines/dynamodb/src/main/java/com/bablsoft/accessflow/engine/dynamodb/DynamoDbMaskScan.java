package com.bablsoft.accessflow.engine.dynamodb;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.engine.dynamodb.PartiQlTokenizer.Kind;
import com.bablsoft.accessflow.engine.dynamodb.PartiQlTokenizer.Token;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Follows a masked attribute through the select list of a PartiQL {@code SELECT}, so a mask does
 * not depend on the name the value comes back under. DynamoDB has no subqueries, joins, aliases or
 * select-list functions; what it does have is the document path, and a path is returned under its
 * <em>last</em> attribute name: {@code SELECT profile.ssn} answers {@code {"ssn": …}}, which no
 * mask on {@code profile} or on a deeper path recognises by name.
 *
 * <ul>
 *   <li>A plain path ({@code ssn}, {@code profile.ssn}, {@code profile['ssn']}) that is, or lies
 *       inside, a masked attribute is masked under the key it returns as, with the strategy of the
 *       policy on that attribute; one that contains a masked attribute has the rest of the mask's
 *       path masked inside its value.</li>
 *   <li>Items come back in no particular order, so they are lined up by key. Once the statement
 *       masks anything, a returned key no plain path accounts for is {@code ***}.</li>
 *   <li>A path through a list index ({@code tags[0]}) is returned under a key this scan does not
 *       predict, and neither does it predict one for anything else — a parenthesised path, which
 *       DynamoDB runs, or a function, an operator or an alias, which it refuses today. Either one
 *       touching a masked attribute, a {@code *} beside other items, or two items returning under
 *       one key, masks every column {@code ***}.</li>
 * </ul>
 *
 * <p>A plain {@code *} is left to the result mapper, which matches each top-level attribute by its
 * own name. A statement that reads no masked attribute yields {@link Plan#NONE}. Names are compared
 * the way the mapper compares them, ignoring case. A mask ref is a dot-path that may start with
 * the table ({@code Users.profile.ssn}). The mapper takes up to two leading segments for that
 * qualification without asking which table the statement reads, so a mask on {@code Users.ssn}
 * masks a returned {@code ssn} on every table; this scan reads a ref the same way, or a path would
 * slip a mask the attribute's own name gets. A longer qualification — a table name with dots in
 * it — counts only when the statement reads that table.
 */
final class DynamoDbMaskScan {

    /**
     * One mask: the strategy, its parameters and the policy behind it ({@code null} for a
     * restricted entry).
     */
    record Mask(MaskingStrategy strategy, Map<String, String> params, UUID policyId) {

        static final Mask FULL = new Mask(MaskingStrategy.FULL, Map.of(), null);
    }

    /** A mask on what lies at {@code path} (lowercased attribute names) below an output value. */
    record PathMask(List<String> path, Mask mask) {
    }

    /**
     * The masking of one output attribute.
     *
     * @param whole the mask on the whole value, or {@code null}
     * @param paths masks inside the value, used when there is no {@code whole}
     */
    record Target(Mask whole, List<PathMask> paths) {

        static final Target UNTOUCHED = new Target(null, List.of());

        boolean isMasked() {
            return whole != null || !paths.isEmpty();
        }
    }

    /**
     * What the statement says about its output attributes.
     *
     * @param maskAll   every output attribute is {@code ***}
     * @param byKey     the returned key of every plain path of the select list, with its masking;
     *                  {@code null} when the statement decides nothing
     * @param policyIds every policy whose attribute the select list reads
     */
    record Plan(boolean maskAll, Map<String, Target> byKey, Set<UUID> policyIds) {

        static final Plan NONE = new Plan(false, null, Set.of());

        boolean isNone() {
            return !maskAll && byKey == null;
        }
    }

    private DynamoDbMaskScan() {
    }

    static Plan scan(PartiQlStatement statement, List<String> restrictedColumns,
                     List<ColumnMaskDirective> columnMasks) {
        if (statement.kind() != PartiQlStatementKind.SELECT) {
            return Plan.NONE;
        }
        var refs = refs(statement.tables(), restrictedColumns, columnMasks);
        if (refs.isEmpty()) {
            return Plan.NONE;
        }
        var items = splitItems(selectList(statement));
        if (items.size() == 1 && isStar(items.get(0))) {
            return Plan.NONE;
        }
        var byKey = new LinkedHashMap<String, Target>();
        var policyIds = new LinkedHashSet<UUID>();
        boolean maskAll = false;
        boolean masked = false;
        for (var item : items) {
            var path = Path.parse(item);
            if (path == null || path.indexed()) {
                // A * beside other items could carry any masked attribute of the table.
                var touched = isStar(item) ? refs.stream().map(Ref::mask).toList()
                        : path == null ? touching(item, refs) : related(path.keys(), refs);
                maskAll |= !touched.isEmpty();
                touched.forEach(mask -> addPolicy(policyIds, mask));
                continue;
            }
            var target = targetFor(path.keys(), refs);
            var previous = byKey.put(path.returnedKey(), target);
            maskAll |= previous != null && (previous.isMasked() || target.isMasked());
            masked |= target.isMasked();
            addPolicy(policyIds, target.whole());
            target.paths().forEach(pathMask -> addPolicy(policyIds, pathMask.mask()));
        }
        if (maskAll) {
            return new Plan(true, null, Set.copyOf(policyIds));
        }
        return masked ? new Plan(false, Map.copyOf(byKey), Set.copyOf(policyIds)) : Plan.NONE;
    }

    private static void addPolicy(Set<UUID> policyIds, Mask mask) {
        if (mask != null && mask.policyId() != null) {
            policyIds.add(mask.policyId());
        }
    }

    // ---- the select list ------------------------------------------------------------------------

    /**
     * The tokens between {@code SELECT} and the {@code FROM} that names the target, less a leading
     * {@code ALL} / {@code DISTINCT} — a quantifier only when a name or a lone {@code *} follows.
     */
    private static List<Token> selectList(PartiQlStatement statement) {
        var tokens = statement.tokens();
        var list = tokens.subList(Math.min(1, tokens.size()),
                Math.max(1, statement.targetIndex() - 1));
        if (list.size() > 1 && (list.get(0).isWord("ALL") || list.get(0).isWord("DISTINCT"))) {
            var next = list.get(1);
            boolean quantifier = next.kind() == Kind.WORD || next.kind() == Kind.QUOTED_IDENT
                    || (next.isSymbol("*") && list.size() == 2);
            if (quantifier) {
                return list.subList(1, list.size());
            }
        }
        return list;
    }

    private static List<List<Token>> splitItems(List<Token> list) {
        var items = new ArrayList<List<Token>>();
        int from = 0;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).depth() == 0 && list.get(i).isSymbol(",")) {
                items.add(list.subList(from, i));
                from = i + 1;
            }
        }
        items.add(list.subList(from, list.size()));
        return items;
    }

    private static boolean isStar(List<Token> item) {
        return item.size() == 1 && item.get(0).isSymbol("*");
    }

    /**
     * A document path: an attribute name, then {@code .name}, {@code ['name']} and {@code [n]}
     * steps.
     *
     * @param keys    the attribute names along the path, lowercased
     * @param last    the last attribute name as written, which the value is returned under
     * @param indexed the path goes through a list index
     */
    private record Path(List<String> keys, String last, boolean indexed) {

        String returnedKey() {
            return last;
        }

        /** The item as a path, or {@code null} when it is anything else. */
        static Path parse(List<Token> item) {
            if (item.isEmpty() || !isName(item.get(0))) {
                return null;
            }
            var keys = new ArrayList<String>();
            var last = item.get(0).identifier();
            keys.add(last.toLowerCase(Locale.ROOT));
            boolean indexed = false;
            int i = 1;
            while (i < item.size()) {
                var token = item.get(i);
                if (token.isSymbol(".") && i + 1 < item.size() && isName(item.get(i + 1))) {
                    last = item.get(i + 1).identifier();
                    i += 2;
                } else if (token.isSymbol("[") && i + 2 < item.size()
                        && item.get(i + 1).kind() == Kind.STRING && item.get(i + 2).isSymbol("]")) {
                    last = unquote(item.get(i + 1));
                    i += 3;
                } else if (token.isSymbol("[") && i + 2 < item.size()
                        && item.get(i + 1).kind() == Kind.NUMBER && item.get(i + 2).isSymbol("]")) {
                    indexed = true;
                    i += 3;
                    continue;
                } else {
                    return null;
                }
                keys.add(last.toLowerCase(Locale.ROOT));
            }
            return new Path(List.copyOf(keys), last, indexed);
        }
    }

    private static boolean isName(Token token) {
        return token.kind() == Kind.WORD || token.kind() == Kind.QUOTED_IDENT;
    }

    private static String unquote(Token string) {
        var text = string.text();
        return text.substring(1, text.length() - 1).replace("''", "'");
    }

    // ---- the masks ------------------------------------------------------------------------------

    /**
     * One mask ref in one of its readings: the attribute path left once a leading table (or
     * {@code schema.table}) is taken off.
     */
    private record Ref(List<String> path, Mask mask, boolean fromDirective) {
    }

    private static List<Ref> refs(Set<String> tables, List<String> restrictedColumns,
                                  List<ColumnMaskDirective> columnMasks) {
        var refs = new ArrayList<Ref>();
        if (columnMasks != null) {
            for (var directive : columnMasks) {
                if (directive != null && !directive.columnRef().isBlank()) {
                    addReadings(refs, tables, directive.columnRef(), new Mask(directive.strategy(),
                            directive.params(), directive.policyId()), true);
                }
            }
        }
        if (restrictedColumns != null) {
            for (var entry : restrictedColumns) {
                if (entry != null && !entry.isBlank()) {
                    addReadings(refs, tables, entry, Mask.FULL, false);
                }
            }
        }
        return refs;
    }

    /** Longest qualification the mapper takes off a ref whatever the table: {@code schema.table}. */
    private static final int MAX_QUALIFIER_SEGMENTS = 2;

    /**
     * A ref's dots are both the table qualification and the document path, so it is read every way
     * it can be: as a path from the item's root; with one or two leading segments taken off,
     * whatever table they name — the mapper's own reading of a returned key; and with a longer
     * leading run taken off when it names a table the statement reads.
     */
    private static void addReadings(List<Ref> refs, Set<String> tables, String entry, Mask mask,
                                    boolean fromDirective) {
        var segments = List.of(entry.trim().toLowerCase(Locale.ROOT).split("\\."));
        refs.add(new Ref(segments, mask, fromDirective));
        for (int q = 1; q < segments.size(); q++) {
            if (q <= MAX_QUALIFIER_SEGMENTS || namesTable(segments.subList(0, q), tables)) {
                refs.add(new Ref(segments.subList(q, segments.size()), mask, fromDirective));
            }
        }
    }

    /** Whether {@code qualifier} is {@code table} or {@code schema.table} for a table that is read. */
    private static boolean namesTable(List<String> qualifier, Set<String> tables) {
        if (tables.contains(PartiQlQueryParser.ANY_TABLE)) {
            return true;
        }
        var whole = String.join(".", qualifier);
        var withoutSchema = String.join(".", qualifier.subList(1, qualifier.size()));
        for (var table : tables) {
            var lower = table.toLowerCase(Locale.ROOT);
            if (lower.equals(whole) || lower.equals(withoutSchema)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The masking of the value a plain path returns. A mask on the path itself or on an attribute
     * above it covers the whole value — the outermost one wins, as it does when the parent is
     * selected; a mask below it is applied inside the value.
     */
    private static Target targetFor(List<String> keys, List<Ref> refs) {
        Ref whole = null;
        var paths = new LinkedHashSet<PathMask>();
        for (var ref : refs) {
            if (isPrefix(ref.path(), keys)) {
                boolean better = whole == null || ref.path().size() < whole.path().size()
                        || (ref.path().size() == whole.path().size()
                        && ref.fromDirective() && !whole.fromDirective());
                if (better) {
                    whole = ref;
                }
            } else if (isPrefix(keys, ref.path())) {
                paths.add(new PathMask(ref.path().subList(keys.size(), ref.path().size()),
                        ref.mask()));
            }
        }
        if (whole != null) {
            return new Target(whole.mask(), List.of());
        }
        return paths.isEmpty() ? Target.UNTOUCHED : new Target(null, List.copyOf(paths));
    }

    /** The masks an indexed path reads: those on it, above it or below it. */
    private static List<Mask> related(List<String> keys, List<Ref> refs) {
        var masks = new ArrayList<Mask>();
        for (var ref : refs) {
            if (isPrefix(ref.path(), keys) || isPrefix(keys, ref.path())) {
                masks.add(ref.mask());
            }
        }
        return masks;
    }

    /**
     * The masks an item that is no path may read: every one a name or a string literal of the item
     * appears in. A string counts because {@code ['name']} is a path step.
     */
    private static List<Mask> touching(List<Token> item, List<Ref> refs) {
        var names = new HashSet<String>();
        for (var token : item) {
            if (isName(token)) {
                names.add(token.identifier().toLowerCase(Locale.ROOT));
            } else if (token.kind() == Kind.STRING) {
                names.add(unquote(token).toLowerCase(Locale.ROOT));
            }
        }
        var masks = new ArrayList<Mask>();
        for (var ref : refs) {
            if (ref.path().stream().anyMatch(names::contains)) {
                masks.add(ref.mask());
            }
        }
        return masks;
    }

    private static boolean isPrefix(List<String> prefix, List<String> of) {
        return prefix.size() <= of.size() && of.subList(0, prefix.size()).equals(prefix);
    }
}
