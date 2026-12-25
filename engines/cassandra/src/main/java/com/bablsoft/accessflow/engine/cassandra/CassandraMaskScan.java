package com.bablsoft.accessflow.engine.cassandra;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.engine.cassandra.CqlTokenizer.Kind;
import com.bablsoft.accessflow.engine.cassandra.CqlTokenizer.Token;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Follows a masked column through the select list of a CQL {@code SELECT}, so a mask does not
 * depend on the name the value comes back under. CQL has no subqueries, joins or CTEs: the one
 * select list between {@code SELECT} and the top-level {@code FROM} is all there is to read, and
 * each item is one result column, in order.
 *
 * <ul>
 *   <li>A bare column ({@code ssn}, {@code ssn AS x}) keeps the mask its policy configures.</li>
 *   <li>Anything computed from a masked column — a function, cast, aggregate, {@code writetime} /
 *       {@code ttl}, arithmetic, a collection element or UDT field, a collection literal — is
 *       {@code ***}: a partial strategy over a derived value would show what it hides on the
 *       column itself.</li>
 *   <li>{@code SELECT JSON} returns one text column holding every selected column, so that column
 *       is {@code ***} as soon as one of them is masked.</li>
 *   <li>Where the list cannot be lined up with the result — a {@code *} among other items, or a
 *       result whose column count differs from the list's — every column is {@code ***}.</li>
 * </ul>
 *
 * <p>A plain {@code *} is left to the result mapper, which matches each returned column by its own
 * name. A statement that reads no masked column yields {@link Plan#NONE}. Identifiers are compared
 * the way the mapper compares them: by name, ignoring case; comments and string literals are never
 * identifiers, and a name followed by {@code (} is a function, not a column.
 *
 * <p>An item that names a column is matched the way the mapper matches a returned column name: on
 * the column alone, whatever table the mask ref names — otherwise {@code SELECT ssn AS x} would
 * slip a mask that {@code SELECT ssn} gets, on another table or on a materialized view of the
 * masked one. Only where no column is named ({@code SELECT JSON *}, a {@code *} beside other
 * items) does the ref's table decide: it must be one the statement reads.
 */
final class CassandraMaskScan {

    /**
     * The masking of one output column.
     *
     * @param strategy  how the value is rendered
     * @param params    the strategy's parameters
     * @param policyIds the masking policies behind it (empty for a bare restricted column)
     */
    record Mask(MaskingStrategy strategy, Map<String, String> params, Set<UUID> policyIds) {

        static Mask full(Set<UUID> policyIds) {
            return new Mask(MaskingStrategy.FULL, Map.of(), Set.copyOf(policyIds));
        }
    }

    /**
     * What the statement says about its output columns.
     *
     * @param maskAll   every output column is {@code ***}
     * @param slots     one entry per select item, {@code null} where the statement masks nothing;
     *                  {@code null} as a whole when the statement decides no column by position
     * @param policyIds every policy whose column the select list reads
     */
    record Plan(boolean maskAll, List<Mask> slots, Set<UUID> policyIds) {

        static final Plan NONE = new Plan(false, null, Set.of());

        boolean isNone() {
            return !maskAll && slots == null;
        }
    }

    private CassandraMaskScan() {
    }

    static Plan scan(CqlStatement statement, List<String> restrictedColumns,
                     List<ColumnMaskDirective> columnMasks) {
        return scan(statement, statement.tables(), restrictedColumns, columnMasks);
    }

    /**
     * @param tables the tables the statement reads: the parser's, plus whatever the executor knows
     *               beyond the text — the base table of a materialized view
     */
    static Plan scan(CqlStatement statement, Set<String> tables, List<String> restrictedColumns,
                     List<ColumnMaskDirective> columnMasks) {
        if (statement.kind() != CqlStatementKind.SELECT) {
            return Plan.NONE;
        }
        var refs = Refs.of(restrictedColumns, columnMasks);
        if (refs.isEmpty()) {
            return Plan.NONE;
        }
        var list = selectList(statement.tokens());
        int start = 0;
        boolean json = isModeKeyword(list, start, "JSON");
        if (json) {
            start++;
        }
        if (isModeKeyword(list, start, "DISTINCT")) {
            start++;
        }
        var items = splitItems(list.subList(start, list.size()));
        if (items.size() == 1 && isStar(items.get(0))) {
            // A plain * is matched by the mapper on each column's own name; SELECT JSON * folds
            // every column of a table that has a masked one into the single text column.
            return json && refs.reads(tables) ? jsonPlan(refs.policyIdsOf(tables)) : Plan.NONE;
        }
        var slots = new ArrayList<Mask>(items.size());
        var policyIds = new LinkedHashSet<UUID>();
        boolean star = false;
        boolean masked = false;
        for (var item : items) {
            star |= hasStar(item);
            var mask = maskOf(withoutAlias(item), refs);
            slots.add(mask);
            if (mask != null) {
                masked = true;
                policyIds.addAll(mask.policyIds());
            }
        }
        if (star && (masked || refs.reads(tables))) {
            // A * beside anything else is no CQL; what it would expand to cannot be counted.
            policyIds.addAll(refs.policyIdsOf(tables));
            return new Plan(true, null, Set.copyOf(policyIds));
        }
        if (!masked) {
            return Plan.NONE;
        }
        return json ? jsonPlan(policyIds)
                : new Plan(false, Collections.unmodifiableList(slots), Set.copyOf(policyIds));
    }

    private static Plan jsonPlan(Set<UUID> policyIds) {
        return new Plan(false, List.of(Mask.full(policyIds)), Set.copyOf(policyIds));
    }

    // ---- the select list ------------------------------------------------------------------------

    /** The tokens between {@code SELECT} and the first top-level {@code FROM}. */
    private static List<Token> selectList(List<Token> tokens) {
        for (int i = 1; i < tokens.size(); i++) {
            if (tokens.get(i).depth() == 0 && tokens.get(i).isWord("FROM")) {
                return tokens.subList(1, i);
            }
        }
        return tokens.subList(Math.min(1, tokens.size()), tokens.size());
    }

    /**
     * {@code JSON} and {@code DISTINCT} are unreserved: the server reads either as the keyword only
     * when a select list can start behind it. Here it is the keyword when a name or a literal
     * follows — two operands in a row are no expression — or when a lone {@code *} does. Followed
     * by anything else ({@code json[0]}, {@code distinct - 1}) it stays in the first item as a
     * name, which makes that item a computed one under either reading.
     */
    private static boolean isModeKeyword(List<Token> list, int i, String keyword) {
        if (i + 1 >= list.size() || !list.get(i).isWord(keyword)) {
            return false;
        }
        var next = list.get(i + 1);
        return switch (next.kind()) {
            case WORD -> !next.isWord("AS");
            case QUOTED_IDENT, STRING, NUMBER -> true;
            case SYMBOL -> next.isSymbol("*") && i + 2 == list.size();
        };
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

    /** No expression starts or ends with {@code *}: an item that does carries the wildcard. */
    private static boolean hasStar(List<Token> item) {
        return !item.isEmpty()
                && (item.get(0).isSymbol("*") || item.get(item.size() - 1).isSymbol("*"));
    }

    /** The item's expression: everything before its top-level {@code AS alias}. */
    private static List<Token> withoutAlias(List<Token> item) {
        for (int i = item.size() - 1; i >= 0; i--) {
            if (item.get(i).depth() == 0 && item.get(i).isWord("AS")) {
                return item.subList(0, i);
            }
        }
        return item;
    }

    private static Mask maskOf(List<Token> expression, Refs refs) {
        if (expression.size() == 1 && isIdentifier(expression.get(0))) {
            return refs.maskFor(expression.get(0).identifier());
        }
        var policyIds = new LinkedHashSet<UUID>();
        boolean masked = false;
        for (int i = 0; i < expression.size(); i++) {
            var token = expression.get(i);
            boolean function = i + 1 < expression.size() && expression.get(i + 1).isSymbol("(");
            var mask = isIdentifier(token) && !function ? refs.maskFor(token.identifier()) : null;
            if (mask != null) {
                masked = true;
                policyIds.addAll(mask.policyIds());
            }
        }
        return masked ? Mask.full(policyIds) : null;
    }

    private static boolean isIdentifier(Token token) {
        return token.kind() == Kind.WORD || token.kind() == Kind.QUOTED_IDENT;
    }

    // ---- the masks that apply to the statement --------------------------------------------------

    /**
     * The mask directives and restricted entries. A ref is {@code column}, {@code table.column} or
     * {@code keyspace.table.column}; a bare column belongs to every table.
     */
    private static final class Refs {

        private record Ref(String keyspace, String table, String column, ColumnMaskDirective directive) {

            static Ref parse(String entry, ColumnMaskDirective directive) {
                var parts = entry.trim().toLowerCase(Locale.ROOT).split("\\.");
                int n = parts.length;
                return new Ref(n > 2 ? parts[n - 3] : null, n > 1 ? parts[n - 2] : null,
                        parts[n - 1], directive);
            }

            boolean reads(Set<String> tables) {
                if (table == null || tables.contains(CqlQueryParser.ANY_TABLE)) {
                    return true;
                }
                for (var name : tables) {
                    var lower = name.toLowerCase(Locale.ROOT);
                    int dot = lower.lastIndexOf('.');
                    var readKeyspace = dot < 0 ? null : lower.substring(0, dot);
                    boolean sameKeyspace = keyspace == null || readKeyspace == null
                            || keyspace.equals(readKeyspace);
                    if (sameKeyspace && table.equals(lower.substring(dot + 1))) {
                        return true;
                    }
                }
                return false;
            }
        }

        private final List<Ref> directives = new ArrayList<>();
        private final List<Ref> restricted = new ArrayList<>();

        static Refs of(List<String> restrictedColumns, List<ColumnMaskDirective> columnMasks) {
            var refs = new Refs();
            if (columnMasks != null) {
                for (var directive : columnMasks) {
                    if (directive != null && !directive.columnRef().isBlank()) {
                        refs.directives.add(Ref.parse(directive.columnRef(), directive));
                    }
                }
            }
            if (restrictedColumns != null) {
                for (var entry : restrictedColumns) {
                    if (entry != null && !entry.isBlank()) {
                        refs.restricted.add(Ref.parse(entry, null));
                    }
                }
            }
            return refs;
        }

        boolean isEmpty() {
            return directives.isEmpty() && restricted.isEmpty();
        }

        /** Whether one of the tables carries a masked column: the test for a form that names none. */
        boolean reads(Set<String> tables) {
            return directives.stream().anyMatch(ref -> ref.reads(tables))
                    || restricted.stream().anyMatch(ref -> ref.reads(tables));
        }

        /** The policies on the columns of the given tables. */
        Set<UUID> policyIdsOf(Set<String> tables) {
            var ids = new LinkedHashSet<UUID>();
            for (var ref : directives) {
                if (ref.reads(tables) && ref.directive().policyId() != null) {
                    ids.add(ref.directive().policyId());
                }
            }
            return ids;
        }

        /**
         * The mask on a named column, exactly as the mapper resolves a returned column of that
         * name — on the column alone, whatever table the ref names: a directive naming a table
         * before a bare one, the first listed among equals, and any directive before a restricted
         * entry.
         */
        Mask maskFor(String identifier) {
            var column = identifier.toLowerCase(Locale.ROOT);
            ColumnMaskDirective best = null;
            boolean bestNamesTable = false;
            for (var ref : directives) {
                boolean better = best == null || (ref.table() != null && !bestNamesTable);
                if (ref.column().equals(column) && better) {
                    best = ref.directive();
                    bestNamesTable = ref.table() != null;
                }
            }
            if (best != null) {
                return new Mask(best.strategy(), best.params(),
                        best.policyId() == null ? Set.of() : Set.of(best.policyId()));
            }
            for (var ref : restricted) {
                if (ref.column().equals(column)) {
                    return Mask.full(Set.of());
                }
            }
            return null;
        }
    }
}
