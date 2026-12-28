package com.bablsoft.accessflow.engine.snowflake;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.engine.snowflake.SnowflakeSqlTokenizer.Kind;
import com.bablsoft.accessflow.engine.snowflake.SnowflakeSqlTokenizer.Token;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Follows masked columns through a {@code SELECT}, so that a mask is applied to the result column
 * that carries the value whatever the statement calls it. {@link SnowflakeResultMapper} matches a
 * mask on the output label alone; this scan adds what the statement says.
 *
 * <p>Columns are identified by name, as the mapper does: the last segment of a mask reference is
 * the column, whatever table the statement reads — the label matcher masks a column called
 * {@code ssn} from any table, so an alias must not undo that. The table a reference names only
 * matters for a value that does not name the column: a whole row ({@code OBJECT_CONSTRUCT(*)},
 * a table alias used as a value), a {@code *} renamed by position or a column read by position
 * counts when the statement reads that table, or when the reference names no table.
 *
 * <p>A reference may also be a path into a field of a semi-structured column, and nothing in it
 * says where the column starts: the mapper masks the field inside a result column named like
 * <em>any</em> earlier segment of {@code public.users.profile.ssn}, on any table. So a select item
 * that is a column so named carries the mapper's mask for that name under any alias, on any
 * table; a field read out of a column that may hold the masked one, or anything computed from
 * it, is fully masked — where the statement reads a table the reference names, only what follows
 * the first such table can be the column. A whole row counts only for a table the reference
 * names: unlike on BigQuery, a reference that names none of the statement's tables is not read
 * as a field of any table's row. The scan
 * keeps one statement-wide set of names that carry a masked value and reads every query of the
 * statement against it:
 * <ul>
 *   <li>a select item that is just such a column keeps the mask of the column, under any alias;
 *   <li>a select item that computes anything from one — a call, an operator, a cast, a scalar
 *       sub-query, a whole row — is fully masked, since a partial mask over {@code REVERSE(ssn)}
 *       would show what the mask hides;
 *   <li>the name a derived table or {@code WITH} item gives such an item joins the set, and so does
 *       the name a column list, a {@code RENAME}, a {@code REPLACE} or a set-operation position
 *       gives it;
 *   <li>the statement's own select list is lined up with the result by position.
 * </ul>
 * Where the scan cannot tell which result column a masked value reaches, it asks for every column
 * to be masked. It never refuses a statement: masks are resolved when a query runs, and scheduled
 * and recurring runs reach the executor without a submission step. A predicate, a grouping or an
 * ordering over a masked column masks nothing.
 */
final class SnowflakeMaskScan {

    // ---- dialect --------------------------------------------------------------------------------

    /** {@code SELECT TOP n}. */
    private static final boolean TOP_PREFIX = true;
    /** {@code $1} reads a column by position. */
    private static final boolean POSITIONAL_COLUMNS = true;
    /** {@code IDENTIFIER('name')} reads a column named by a string. */
    private static final boolean IDENTIFIER_CALL = true;
    /** A double-quoted string may be an identifier, depending on a server setting. */
    private static final boolean DOUBLE_QUOTED_NAMES = false;
    /** A mask reference may go on into a nested field of the column. */
    private static final boolean NESTED_REFERENCES = true;
    /** A reference that names no table the statement reads may be a field of any table's row. */
    private static final boolean NESTED_IN_ANY_ROW = false;
    /** {@code FROM t, t.items}: an array held by a row is a source of its own. */
    private static final boolean ROW_ARRAY_SOURCES = false;
    /** {@code column:field} reads a field of the column, as {@code column.field} does. */
    private static final boolean COLON_PATHS = true;
    /** A second result column of the same name comes back as {@code name_1}. */
    private static final boolean RENAMES_DUPLICATES = false;
    /** {@code ARRAY<…>} and {@code STRUCT<…>} type syntax, whose commas separate nothing. */
    private static final boolean ANGLE_TYPES = false;
    /** A table function that returns an earlier statement's result, masked columns included. */
    private static final String STORED_RESULT_FUNCTION = "RESULT_SCAN";

    // ---- vocabulary -----------------------------------------------------------------------------

    private static final Set<String> JOIN_WORDS = Set.of(
            "INNER", "LEFT", "RIGHT", "FULL", "OUTER", "CROSS", "NATURAL", "ASOF", "SEMI", "ANTI");
    /** Words of a FROM list that are neither a table nor an alias. */
    private static final Set<String> FROM_WORDS = Set.of(
            "INNER", "LEFT", "RIGHT", "FULL", "OUTER", "CROSS", "NATURAL", "ASOF", "SEMI", "ANTI",
            "AS", "WITH", "OFFSET", "FOR", "SYSTEM_TIME", "SYSTEM_VERSION", "OF", "VERSION",
            "TIMESTAMP", "PIVOT", "UNPIVOT", "SAMPLE", "TABLESAMPLE", "AT", "BEFORE", "CHANGES",
            "MATCH_RECOGNIZE", "VIEW", "ONLY", "REPEATABLE", "SEED", "BERNOULLI", "SYSTEM", "ROW",
            "BLOCK", "ROWS", "PERCENT", "UPDATE", "JOIN", "ON", "USING", "LATERAL");
    /** Those of them that are a keyword only in front of a bracket, or inside one. */
    private static final Set<String> BRACKETED_FROM_WORDS = Set.of(
            "SEED", "REPEATABLE", "AT", "BEFORE", "CHANGES", "MATCH_RECOGNIZE", "PERCENT", "ROWS",
            "ROW", "BLOCK", "SYSTEM", "BERNOULLI");
    /** Words that end a select item without naming it. */
    private static final Set<String> NOT_AN_ALIAS = Set.of(
            "END", "NULL", "TRUE", "FALSE", "UNKNOWN", "NULLS", "FIRST", "LAST", "ASC", "DESC",
            "YEAR", "QUARTER", "MONTH", "WEEK", "DAY", "HOUR", "MINUTE", "SECOND", "MILLISECOND",
            "MICROSECOND", "NANOSECOND", "YEARS", "QUARTERS", "MONTHS", "WEEKS", "DAYS", "HOURS",
            "MINUTES", "SECONDS", "MILLISECONDS", "MICROSECONDS", "NANOSECONDS");
    /** Pipe operators that neither add nor rename a column. */
    private static final Set<String> PASSIVE_PIPES = Set.of(
            "WHERE", "LIMIT", "ORDER", "TABLESAMPLE", "DISTINCT");
    /** Pipe operators whose result can be given a table alias. */
    private static final Set<String> ALIASED_PIPES = Set.of("CALL", "PIVOT", "UNPIVOT");
    private static final Set<String> TYPE_WORDS = Set.of("ARRAY", "STRUCT", "MAP", "RANGE");
    /** Stands for every table, where a mask reference names none. */
    private static final String ANY_TABLE = "*";
    /** Stands for a row of every table, where a mask reference may be a path into a column. */
    private static final String ANY_ROW = "?";

    private SnowflakeMaskScan() {
    }

    // ---- result ---------------------------------------------------------------------------------

    /**
     * What the statement makes of one result column.
     *
     * @param carried the masked column the result column is, when it is exactly that column;
     *                {@code null} when the value is computed and has to be fully masked
     * @param sources the masked columns the value comes from
     */
    record Verdict(String carried, Set<String> sources) {

        Verdict {
            sources = Set.copyOf(sources);
        }

        static Verdict column(String column) {
            return new Verdict(column, Set.of(column));
        }

        static Verdict computed(Set<String> sources) {
            return new Verdict(null, sources);
        }

        boolean computed() {
            return carried == null;
        }

        Verdict merge(Verdict other) {
            if (other == null || equals(other)) {
                return this;
            }
            var all = new HashSet<>(sources);
            all.addAll(other.sources);
            return computed(all);
        }
    }

    /**
     * Select items lined up with the result: {@code head} from the first column on, {@code tail}
     * up to the last. With {@code exact} the result has exactly the head's columns; with
     * {@code named} the columns in between come from a {@code *} whose names the result keeps.
     */
    private record Positions(List<Verdict> head, List<Verdict> tail, boolean exact, boolean named) {
    }

    /** What a statement does to its result columns. */
    static final class Plan {

        /** No mask applies to the statement: the label alone decides. */
        static final Plan NONE = new Plan(false, List.of(), Map.of(), Set.of(), false);

        private final boolean maskAll;
        private final List<Positions> positions;
        private final Map<String, Verdict> names;
        private final Set<String> sources;
        private final boolean hideLabels;

        private Plan(boolean maskAll, List<Positions> positions, Map<String, Verdict> names,
                     Set<String> sources, boolean hideLabels) {
            this.maskAll = maskAll;
            this.positions = positions;
            this.names = names;
            this.sources = sources;
            this.hideLabels = hideLabels;
        }

        private static Plan all(Set<String> sources) {
            return new Plan(true, List.of(), Map.of(), Set.copyOf(sources), false);
        }

        private Plan hidingLabels() {
            return new Plan(maskAll, positions, names, sources, true);
        }

        /** The scan could not place a masked value: every column is to be fully masked. */
        boolean maskAll() {
            return maskAll;
        }

        /**
         * The result's column labels may themselves be masked values — a dynamic {@code PIVOT}
         * names a column after each value it finds — so none of them is to be shown.
         */
        boolean hideLabels() {
            return hideLabels;
        }

        /**
         * One verdict per result column, in result order; {@code null} where the statement says
         * nothing and the label decides. A select list that does not line up with the result
         * places nothing, so every column is computed.
         */
        List<Verdict> resolve(List<String> labels) {
            int count = labels.size();
            var out = new ArrayList<Verdict>(count);
            for (int i = 0; i < count; i++) {
                out.add(null);
            }
            boolean all = maskAll;
            var named = new boolean[count];
            for (var placed : positions) {
                int head = placed.head().size();
                int tail = placed.tail().size();
                if (placed.exact() ? count != head : count < head + tail) {
                    all = true;
                    break;
                }
                for (int i = 0; i < head; i++) {
                    out.set(i, merge(out.get(i), placed.head().get(i)));
                }
                for (int i = 0; i < tail; i++) {
                    int at = count - tail + i;
                    out.set(at, merge(out.get(at), placed.tail().get(i)));
                }
                for (int i = head; placed.named() && i < count - tail; i++) {
                    named[i] = true;
                }
            }
            for (int i = 0; i < count; i++) {
                if (all) {
                    out.set(i, Verdict.computed(sources));
                    continue;
                }
                var byLabel = byLabel(labels, i);
                if (named[i]) {
                    // The column is its label's and whatever another operand puts under it.
                    out.set(i, merge(byLabel, out.get(i)));
                } else if (out.get(i) == null) {
                    out.set(i, byLabel);
                }
            }
            return out;
        }

        private Verdict byLabel(List<String> labels, int i) {
            if (labels.get(i) == null) {
                return null;
            }
            var label = labels.get(i).strip().toLowerCase(Locale.ROOT);
            var named = names.get(label);
            int suffix = label.lastIndexOf('_');
            if (named != null || !RENAMES_DUPLICATES || suffix <= 0
                    || !label.substring(suffix + 1).chars().allMatch(Character::isDigit)
                    || suffix == label.length() - 1) {
                return named;
            }
            // name_1 next to name: the server renamed a second column called name.
            var base = label.substring(0, suffix);
            for (var other : labels) {
                if (other != null && other.strip().toLowerCase(Locale.ROOT).equals(base)) {
                    return names.get(base);
                }
            }
            return null;
        }

        private static Verdict merge(Verdict left, Verdict right) {
            return left == null ? right : left.merge(right);
        }
    }

    /**
     * Reads the statement against the masks of the request. Returns {@link Plan#NONE} — without
     * scanning — when the statement is not a read, or when it neither names a masked column nor
     * reads a table that has one.
     */
    static Plan plan(SnowflakeStatement statement, List<String> restrictedColumns,
                     List<ColumnMaskDirective> columnMasks) {
        if (!statement.kind().isRead()) {
            return Plan.NONE;
        }
        var targets = Targets.of(statement.tables(), restrictedColumns, columnMasks);
        if (targets.isEmpty() || !targets.concerns(statement.tokens())) {
            return Plan.NONE;
        }
        var tokens = tokens(statement.tokens());
        if (tokens == null) {
            return Plan.all(targets.names());
        }
        Plan plan;
        try {
            plan = new Scan(tokens, targets).run();
        } catch (RuntimeException | StackOverflowError ex) {
            // A statement the walk runs off the end of, nests too deeply for, or trips over in
            // any other way is one it did not understand: mask everything, never fail the read.
            plan = Plan.all(targets.names());
        }
        // A masked value fed to a PIVOT masks every value; a dynamic one also writes the values
        // it finds into the column labels, which masking a value does not reach.
        return plan.maskAll() && labelsFromData(tokens) ? plan.hidingLabels() : plan;
    }

    /**
     * Whether a {@code PIVOT} takes its columns from data: {@code IN (ANY …)} or {@code IN} over
     * a query, where a fixed one lists the values itself.
     */
    private static boolean labelsFromData(List<Tok> t) {
        for (int i = 0; i + 1 < t.size(); i++) {
            if (!t.get(i).word("PIVOT") || !t.get(i + 1).sym("(")) {
                continue;
            }
            int depth = t.get(i + 1).depth();
            boolean values = false;
            for (int j = i + 2; j < t.size() && t.get(j).depth() > depth; j++) {
                var tok = t.get(j);
                if (tok.word("IN") && tok.depth() == depth + 1) {
                    values = true;
                } else if (values && (tok.word("ANY") || tok.word("SELECT") || tok.word("WITH")
                        || tok.word("FROM") || tok.word("TABLE") || tok.word("VALUES"))) {
                    return true;
                }
            }
        }
        return false;
    }

    // ---- masked columns -------------------------------------------------------------------------

    /**
     * The masked columns that can be in a statement's result.
     *
     * @param columns masked column names: an item naming one is traced whatever table it reads
     * @param rows    the masked columns of the tables the statement reads — what a whole row or a
     *                positional read can hold
     * @param nested  columns holding a masked nested field, with the paths to those fields
     * @param carried every name a column holding a masked nested field can have: the mapper
     *                masks a column so named on any table, so an alias must not undo it
     * @param tables  the tables that have a masked column; {@code *} when a reference names
     *                none, {@code ?} when one may be a nested path into a column of any table
     */
    private record Targets(Set<String> columns, Set<String> rows,
                           Map<String, List<List<String>>> nested, Set<String> carried,
                           Set<String> tables) {

        static Targets of(Set<String> tables, List<String> restrictedColumns,
                          List<ColumnMaskDirective> columnMasks) {
            var targets = new Targets(new LinkedHashSet<>(), new LinkedHashSet<>(),
                    new HashMap<>(), new LinkedHashSet<>(), new HashSet<>());
            if (columnMasks != null) {
                for (var directive : columnMasks) {
                    if (directive != null) {
                        targets.add(directive.columnRef(), tables);
                    }
                }
            }
            if (restrictedColumns != null) {
                for (var entry : restrictedColumns) {
                    targets.add(entry, tables);
                }
            }
            return targets;
        }

        private void add(String ref, Set<String> tables) {
            if (ref == null || ref.isBlank()) {
                return;
            }
            var segments = List.of(ref.strip().toLowerCase(Locale.ROOT)
                    .replace("\"", "").replace("`", "").split("\\."));
            int last = segments.size() - 1;
            columns.add(segments.get(last));
            this.tables.add(last == 0 ? ANY_TABLE : segments.get(last - 1));
            if (last == 0 || reads(tables, segments.get(last - 1))) {
                rows.add(segments.get(last));
            }
            if (!NESTED_REFERENCES) {
                return;
            }
            // [dataset.][table.]column.field…: nothing says where the column starts. Where the
            // statement reads a table the reference names, the column comes after it; otherwise any
            // segment but the last may be the column, on any table. The first such table counts:
            // a later segment of the same name may as well be a column of it.
            boolean unnamed = tables.contains(SnowflakeTableReferences.ANY);
            int table = -1;
            for (int i = last - 1; i >= 0; i--) {
                if (!unnamed && reads(tables, segments.get(i))) {
                    table = i;
                    this.tables.add(segments.get(i));
                }
            }
            for (int column = 0; column < last; column++) {
                carried.add(segments.get(column));
                if (column > table) {
                    nested.computeIfAbsent(segments.get(column), key -> new ArrayList<>())
                            .add(segments.subList(column + 1, segments.size()));
                    if (table >= 0 || unnamed) {
                        rows.add(segments.get(column));
                    }
                }
            }
            if (unnamed || (NESTED_IN_ANY_ROW && !reads(tables, segments.get(0)))) {
                // The first segment may be a column: a row of any table may hold the field.
                this.tables.add(ANY_ROW);
            }
        }

        /** Whether the statement reads {@code table}; {@code *} stands for a table it cannot name. */
        private static boolean reads(Set<String> tables, String table) {
            for (var read : tables) {
                var name = read.substring(read.lastIndexOf('.') + 1);
                if (read.equals(SnowflakeTableReferences.ANY) || name.equals(table)
                        || (name.endsWith("*") && table.startsWith(name.substring(0, name.length() - 1)))) {
                    return true;
                }
            }
            return false;
        }

        boolean isEmpty() {
            return columns.isEmpty();
        }

        /**
         * Whether the statement can return a masked value other than under the column's own name:
         * it reads a table that has a masked column, or its text names one.
         */
        boolean concerns(List<Token> tokens) {
            if (!rows.isEmpty() || tables.contains(ANY_ROW)) {
                return true;
            }
            for (var token : tokens) {
                if (token.kind() == Kind.NUMBER || token.kind() == Kind.SYMBOL) {
                    continue;
                }
                var text = token.text().toLowerCase(Locale.ROOT);
                for (var column : columns) {
                    if (text.contains(column)) {
                        return true;
                    }
                }
                // A column holding a masked field is masked under its own name as well.
                for (var column : carried) {
                    if (text.contains(column)) {
                        return true;
                    }
                }
            }
            return false;
        }

        Set<String> names() {
            var names = new LinkedHashSet<>(columns);
            names.addAll(nested.keySet());
            return names;
        }
    }

    // ---- tokens ---------------------------------------------------------------------------------

    private enum Type { WORD, QUOTED, STRING, NUMBER, SYMBOL, OTHER }

    /**
     * @param upper the keyword, for an unquoted word; empty otherwise
     * @param name  the identifier as names are compared here: lower case, quotes off
     * @param depth nesting depth counting every bracket kind
     */
    private record Tok(Type type, String text, String upper, String name, int depth, int start,
                       int end) {

        boolean ident() {
            return type == Type.WORD || type == Type.QUOTED;
        }

        boolean word(String keyword) {
            return type == Type.WORD && upper.equals(keyword);
        }

        boolean sym(String symbol) {
            return type == Type.SYMBOL && text.equals(symbol);
        }

        boolean open() {
            return type == Type.SYMBOL && (text.equals("(") || text.equals("[") || text.equals("{"));
        }

        boolean close() {
            return type == Type.SYMBOL && (text.equals(")") || text.equals("]") || text.equals("}"));
        }

        /** A quoted identifier holding a whole dotted path. */
        boolean dotted() {
            return type == Type.QUOTED && name.indexOf('.') >= 0;
        }

        Tok at(int newDepth) {
            return new Tok(type, text, upper, name, newDepth, start, end);
        }
    }

    /** The statement's tokens with depths recounted over all bracket kinds; null if unbalanced. */
    private static List<Tok> tokens(List<Token> tokens) {
        var out = new ArrayList<Tok>(tokens.size());
        int depth = 0;
        for (var token : tokens) {
            var type = type(token);
            var tok = new Tok(type, token.text(),
                    type == Type.WORD ? token.value() : "",
                    type == Type.WORD || type == Type.QUOTED
                            ? token.identifier().toLowerCase(Locale.ROOT) : "",
                    depth, token.start(), token.end());
            if (tok.close()) {
                depth--;
                if (depth < 0) {
                    return null;
                }
                tok = tok.at(depth);
            } else if (tok.open()) {
                depth++;
            }
            out.add(tok);
        }
        if (depth != 0) {
            return null;
        }
        if (ANGLE_TYPES) {
            nestTypeArguments(out);
        }
        return out;
    }

    private static Type type(Token token) {
        if (token.kind() == Kind.WORD) {
            return Type.WORD;
        }
        if (token.kind() == Kind.QUOTED_IDENT) {
            return Type.QUOTED;
        }
        if (token.kind() == Kind.STRING) {
            return Type.STRING;
        }
        if (token.kind() == Kind.NUMBER) {
            return Type.NUMBER;
        }
        return token.kind() == Kind.SYMBOL ? Type.SYMBOL : Type.OTHER;
    }

    /**
     * Pushes the inside of {@code ARRAY<…>} / {@code STRUCT<…>} one level down, so its commas do
     * not split a select list. Only a run of type-like tokens that closes counts — {@code a < b}
     * stays a comparison.
     */
    private static void nestTypeArguments(List<Tok> tokens) {
        for (int i = 0; i + 1 < tokens.size(); i++) {
            if (!(tokens.get(i).type() == Type.WORD && TYPE_WORDS.contains(tokens.get(i).upper())
                    && tokens.get(i + 1).sym("<"))) {
                continue;
            }
            int angle = 0;
            int end = -1;
            for (int j = i + 1; j < tokens.size(); j++) {
                var tok = tokens.get(j);
                if (tok.sym("<")) {
                    angle++;
                } else if (tok.sym(">")) {
                    angle--;
                    if (angle == 0) {
                        end = j;
                        break;
                    }
                } else if (!(tok.type() == Type.WORD || tok.type() == Type.QUOTED
                        || tok.type() == Type.STRING || tok.type() == Type.NUMBER || tok.sym(",")
                        || tok.sym("(") || tok.sym(")") || tok.sym(":"))) {
                    // A field may be a quoted name, and may carry a COMMENT 'text'.
                    break;
                }
            }
            for (int j = i + 2; j < end; j++) {
                tokens.set(j, tokens.get(j).at(tokens.get(j).depth() + 1));
            }
        }
    }

    // ---- scan -----------------------------------------------------------------------------------

    /**
     * One select item.
     *
     * @param verdict the masked value it carries, or {@code null}
     * @param name    the name it gives its column, or {@code null} when the server makes one up
     * @param star    a {@code *} item, which keeps the names of what it expands to
     */
    private record Item(Verdict verdict, String name, boolean star) {

        static final Item STAR = new Item(null, null, true);
    }

    /** One operand of a set operation; {@code items} is null for a source that is no select. */
    private record Branch(List<Item> items) {

        static final Branch ALL_COLUMNS = new Branch(List.of(Item.STAR));
        static final Branch OPAQUE = new Branch(null);

        boolean hasStar() {
            return items != null && items.stream().anyMatch(Item::star);
        }
    }

    /**
     * The columns a query returns.
     *
     * @param piped  pipe operators follow, so positions are not the select list's
     * @param byName the set operation matches columns by name, not position
     */
    private record Outputs(List<Branch> branches, boolean piped, boolean byName) {

        static final Outputs NONE = new Outputs(List.of(), false, false);
    }

    private static final class Collected {
        private final List<Branch> branches = new ArrayList<>();
        private boolean piped;
        private boolean byName;
    }

    private static final class Scan {

        private final List<Tok> t;
        private final int[] close;
        private final boolean[] inWithExpression;
        private final Map<String, Verdict> tainted = new HashMap<>();
        private final Map<String, List<List<String>>> nested;
        /** Names a whole row with a masked value can go by: tables, aliases, WITH items. */
        private final Set<String> rows = new HashSet<>();
        private final Set<String> maskedTables;
        private final Set<String> carriedNames;
        private final Set<String> all;
        /** What a row of a table the statement reads can hold; empty when none has a masked column. */
        private final Set<String> tableRows;
        /** What derived tables and WITH items hand on. */
        private final Set<String> handedOn = new HashSet<>();
        /** Aliases of the select list being read: a later item may use one as a column. */
        private Map<String, Verdict> aliases = Map.of();
        private boolean maskAll;
        private boolean changed;
        private boolean itemSensitive;

        Scan(List<Tok> tokens, Targets targets) {
            this.t = tokens;
            this.close = new int[tokens.size()];
            this.inWithExpression = new boolean[tokens.size()];
            this.nested = targets.nested();
            this.all = Set.copyOf(targets.names());
            this.tableRows = Set.copyOf(targets.rows());
            this.maskedTables = Set.copyOf(targets.tables());
            this.carriedNames = Set.copyOf(targets.carried());
            for (var column : targets.columns()) {
                tainted.put(column, Verdict.column(column));
            }
            var open = new ArrayDeque<Integer>();
            for (int i = 0; i < tokens.size(); i++) {
                if (tokens.get(i).open()) {
                    open.push(i);
                } else if (tokens.get(i).close()) {
                    close[open.pop()] = i;
                }
            }
            for (int i = 0; i + 1 < tokens.size(); i++) {
                if (tokens.get(i).word("WITH") && tokens.get(i + 1).sym("(")) {
                    for (int j = i + 2; j < close[i + 1]; j++) {
                        inWithExpression[j] = true;
                    }
                }
                if (tokens.get(i).word(STORED_RESULT_FUNCTION) && tokens.get(i + 1).sym("(")) {
                    maskAll = true;
                }
            }
        }

        Plan run() {
            Outputs top = Outputs.NONE;
            int passes = Math.min(t.size() + 2, 200);
            changed = true;
            for (int pass = 0; pass < passes && changed && !maskAll; pass++) {
                changed = false;
                top = query(0, t.size());
            }
            if (maskAll || changed) {
                return Plan.all(all);
            }
            return plan(top);
        }

        // ---- the statement's own columns ----------------------------------------------------------

        private Plan plan(Outputs top) {
            var names = new HashMap<>(tainted);
            var positions = new ArrayList<Positions>();
            boolean byName = top.piped() || top.byName();
            for (int b = 0; b < top.branches().size(); b++) {
                var branch = top.branches().get(b);
                if (branch.items() == null) {
                    continue;
                }
                var items = branch.items();
                int firstStar = -1;
                int lastStar = -1;
                for (int i = 0; i < items.size(); i++) {
                    if (items.get(i).star()) {
                        firstStar = firstStar < 0 ? i : firstStar;
                        lastStar = i;
                    }
                }
                if (b > 0 && firstStar >= 0 && wholeRow() != null) {
                    // A later operand's * cannot be lined up with the first operand's columns.
                    return Plan.all(all);
                }
                if (byName || (b == 0 && firstStar >= 0)) {
                    for (var item : items) {
                        if (item.verdict() == null) {
                            continue;
                        }
                        if (item.name() == null) {
                            return Plan.all(all);
                        }
                        names.merge(item.name(), item.verdict(), Verdict::merge);
                    }
                }
                if (byName) {
                    continue;
                }
                if (items.stream().noneMatch(item -> item.verdict() != null)) {
                    // Nothing to place: the count of this select list does not matter.
                    if (b == 0 && firstStar >= 0) {
                        positions.add(new Positions(List.of(), List.of(), false, true));
                    }
                    continue;
                }
                if (firstStar < 0) {
                    positions.add(new Positions(verdicts(items, 0, items.size()), List.of(), true,
                            false));
                    continue;
                }
                for (int i = firstStar; i <= lastStar; i++) {
                    if (items.get(i).verdict() != null) {
                        return Plan.all(all);
                    }
                }
                positions.add(new Positions(verdicts(items, 0, firstStar),
                        verdicts(items, lastStar + 1, items.size()), false, b == 0));
            }
            return new Plan(false, List.copyOf(positions), Map.copyOf(names), all, false);
        }

        private static List<Verdict> verdicts(List<Item> items, int from, int to) {
            var out = new ArrayList<Verdict>(to - from);
            for (int i = from; i < to; i++) {
                out.add(items.get(i).verdict());
            }
            return java.util.Collections.unmodifiableList(out);
        }

        // ---- queries ----------------------------------------------------------------------------

        /** Reads the query in {@code [from, to)}: WITH items, set operands, pipe operators. */
        private Outputs query(int from, int to) {
            while (from < to && sym(from, "(") && close[from] == to - 1) {
                from++;
                to--;
            }
            if (from >= to) {
                maskAll = true;
                return Outputs.NONE;
            }
            int depth = t.get(from).depth();
            if (word(from, "WITH")) {
                from = withItems(from, to);
                if (from < 0 || from >= to) {
                    maskAll = true;
                    return Outputs.NONE;
                }
            }
            int pipe = pipeAt(from, to, depth);
            int end = pipe < 0 ? to : pipe;
            var collected = new Collected();
            int start = from;
            int i = from;
            while (i < end) {
                var tok = t.get(i);
                if (tok.depth() == depth && setOperator(i)) {
                    operand(start, i, depth, collected);
                    i = setModifiers(i + 1, end, depth, collected);
                    start = i;
                    continue;
                }
                i = tok.open() ? close[i] + 1 : i + 1;
            }
            operand(start, end, depth, collected);
            if (pipe < 0) {
                return new Outputs(List.copyOf(collected.branches), collected.piped,
                        collected.byName);
            }
            // The operators that follow know a column by its name alone.
            var piped = new Outputs(List.copyOf(collected.branches), true, collected.byName);
            register(piped, null);
            pipes(pipe, to, depth);
            return piped;
        }

        private boolean setOperator(int i) {
            var tok = t.get(i);
            if (tok.word("UNION") || tok.word("INTERSECT") || tok.word("MINUS")) {
                return true;
            }
            // * EXCEPT (a, b) drops columns; EXCEPT (SELECT …) is the set operation.
            return tok.word("EXCEPT")
                    && !(sym(i - 1, "*") && sym(i + 1, "(") && !isQuery(i + 1));
        }

        private int setModifiers(int i, int to, int depth, Collected collected) {
            while (i < to && t.get(i).depth() == depth) {
                var tok = t.get(i);
                if (tok.word("NAME") || tok.word("CORRESPONDING")) {
                    collected.byName = true;
                    i++;
                } else if (tok.word("ALL") || tok.word("DISTINCT") || tok.word("BY")
                        || tok.word("STRICT") || tok.word("ON")) {
                    i++;
                } else if (tok.sym("(") && !isQuery(i)
                        && (word(i - 1, "BY") || word(i - 1, "CORRESPONDING") || word(i - 1, "ON"))) {
                    i = close[i] + 1;
                } else {
                    break;
                }
            }
            return i;
        }

        private void operand(int from, int to, int depth, Collected collected) {
            if (from >= to) {
                maskAll = true;
                return;
            }
            var first = t.get(from);
            if (first.sym("(") && isQuery(from) && (close[from] + 1 >= to || endsQuery(close[from] + 1))) {
                var inner = query(from + 1, close[from]);
                trailing(close[from] + 1, to, depth);
                collected.branches.addAll(inner.branches());
                collected.piped |= inner.piped();
                collected.byName |= inner.byName();
            } else if (first.word("SELECT")) {
                collected.branches.add(select(from, to, depth));
            } else if (first.word("FROM")) {
                int end = fromEnd(from + 1, to, depth);
                fromList(from + 1, end, depth);
                trailing(end, to, depth);
                collected.branches.add(Branch.ALL_COLUMNS);
            } else if (first.word("TABLE") && ident(from + 1)) {
                int end = pathEnd(from + 1, to);
                addRow(t.get(end - 1));
                trailing(end, to, depth);
                collected.branches.add(Branch.ALL_COLUMNS);
            } else {
                // VALUES, or something this scan has no reading of.
                if (rawMention(from, to)) {
                    maskAll = true;
                }
                collected.branches.add(Branch.OPAQUE);
            }
        }

        /** A word that can follow a parenthesised query without making it an expression. */
        private boolean endsQuery(int i) {
            return word(i, "ORDER") || word(i, "LIMIT") || word(i, "OFFSET") || word(i, "FETCH");
        }

        /** Clauses after the FROM list filter, group and order: they put nothing in a column. */
        private void trailing(int from, int to, int depth) {
            for (int i = from; i < to; ) {
                var tok = t.get(i);
                if (tok.depth() == depth && (tok.word("SELECT") || tok.word("JOIN")
                        || tok.word("LATERAL") || (tok.word("FROM") && !word(i - 1, "DISTINCT")))) {
                    // Not a tail this scan knows: more sources may follow.
                    maskAll = true;
                    return;
                }
                i = tok.open() ? close[i] + 1 : i + 1;
            }
        }

        private Branch select(int from, int to, int depth) {
            int i = from + 1;
            while (i < to) {
                if (word(i, "DISTINCT") || word(i, "ALL")) {
                    i++;
                } else if (word(i, "AS") && (word(i + 1, "STRUCT") || word(i + 1, "VALUE"))) {
                    i += 2;
                } else if (TOP_PREFIX && word(i, "TOP") && type(i + 1) == Type.NUMBER) {
                    i += 2;
                } else {
                    break;
                }
            }
            int fromAt = -1;
            for (int j = i; j < to; ) {
                var tok = t.get(j);
                if (tok.depth() == depth && tok.word("FROM") && !word(j - 1, "DISTINCT")) {
                    fromAt = j;
                    break;
                }
                j = tok.open() ? close[j] + 1 : j + 1;
            }
            if (fromAt >= 0) {
                // Sources first: what a derived table names is known before the items are read.
                int end = fromEnd(fromAt + 1, to, depth);
                fromList(fromAt + 1, end, depth);
                trailing(end, to, depth);
            }
            return new Branch(items(i, fromAt < 0 ? to : fromAt, depth));
        }

        // ---- WITH -------------------------------------------------------------------------------

        /** Reads the WITH items starting at {@code from}; returns the index after them, or -1. */
        private int withItems(int from, int to) {
            int i = from + 1;
            if (word(i, "RECURSIVE")) {
                i++;
            }
            while (true) {
                if (i >= to || !ident(i)) {
                    return -1;
                }
                var name = t.get(i);
                i++;
                List<String> columns = null;
                if (sym(i, "(")) {
                    columns = names(i);
                    if (columns == null) {
                        return -1;
                    }
                    i = close[i] + 1;
                }
                if (!word(i, "AS")) {
                    return -1;
                }
                i++;
                if (word(i, "NOT")) {
                    i++;
                }
                if (word(i, "MATERIALIZED")) {
                    i++;
                }
                if (!sym(i, "(") || close[i] >= to) {
                    return -1;
                }
                addRow(name);
                register(query(i + 1, close[i]), columns);
                i = close[i] + 1;
                if (!sym(i, ",")) {
                    return i;
                }
                i++;
            }
        }

        /**
         * Records the names under which a derived table or WITH item hands on a masked value.
         * A value it hands on under a name this scan cannot know masks the whole result.
         */
        private void register(Outputs outputs, List<String> columns) {
            var branches = outputs.branches();
            for (int b = 0; b < branches.size(); b++) {
                var branch = branches.get(b);
                if (branch.items() == null) {
                    continue;
                }
                var items = branch.items();
                if ((columns != null || b > 0) && branch.hasStar() && wholeRow() != null) {
                    // A * renamed by position: any of its columns may be the masked one.
                    maskAll = true;
                    return;
                }
                for (int i = 0; i < items.size(); i++) {
                    var verdict = items.get(i).verdict();
                    if (verdict == null) {
                        continue;
                    }
                    var name = items.get(i).name();
                    if (columns != null) {
                        if (outputs.piped() || outputs.byName() || branch.hasStar()
                                || columns.size() != items.size()) {
                            maskAll = true;
                            return;
                        }
                        taint(columns.get(i), verdict);
                    } else if (b == 0 || outputs.byName()) {
                        if (name == null) {
                            maskAll = true;
                            return;
                        }
                        taint(name, verdict);
                    } else {
                        // A later operand's column goes by the first operand's name for it.
                        var first = branches.get(0);
                        if (first.items() == null || first.hasStar() || branch.hasStar()
                                || first.items().size() != items.size()
                                || first.items().get(i).name() == null) {
                            maskAll = true;
                            return;
                        }
                        taint(first.items().get(i).name(), verdict);
                        if (name != null) {
                            taint(name, verdict);
                        }
                    }
                }
            }
        }

        /**
         * What a whole row, a {@code *} renamed by position or a column read by position can
         * hold: the masked columns of the tables the statement reads and whatever a derived table
         * hands on. Null when that is nothing — a whole row of a table without a masked column.
         */
        private Set<String> wholeRow() {
            if (tableRows.isEmpty() && handedOn.isEmpty()) {
                return null;
            }
            return add(tableRows, handedOn);
        }

        /**
         * What a row used as a value can hold — rendered ({@code TO_JSON_STRING(t)}), taken apart
         * or just returned. Beyond {@link #wholeRow()}, a reference that may be a nested path
         * counts for a row of any table.
         */
        private Set<String> rowValue() {
            var row = wholeRow();
            if (!maskedTables.contains(ANY_ROW)) {
                return row;
            }
            return row == null ? all : add(row, all);
        }

        private void taint(String name, Verdict verdict) {
            if (handedOn.addAll(verdict.sources())) {
                changed = true;
            }
            var known = tainted.get(name);
            var merged = known == null ? verdict : known.merge(verdict);
            if (!merged.equals(known)) {
                tainted.put(name, merged);
                changed = true;
            }
        }

        private void addRow(Tok tok) {
            var name = tok.name();
            if (tok.dotted()) {
                name = name.substring(name.lastIndexOf('.') + 1);
            }
            if (!name.isEmpty() && rows.add(name)) {
                changed = true;
            }
        }

        // ---- select list ------------------------------------------------------------------------

        /**
         * Reads a select list. An item may use another item's alias as a column
         * ({@code ssn AS x, UPPER(x)}), so the list is read again until its aliases settle.
         */
        private List<Item> items(int from, int to, int depth) {
            var outer = aliases;
            var known = new HashMap<>(outer);
            aliases = known;
            List<Item> items = List.of();
            boolean grew = true;
            for (int round = 0; grew && !maskAll; round++) {
                items = readItems(from, to, depth);
                grew = false;
                for (var item : items) {
                    if (item.verdict() == null || item.name() == null) {
                        continue;
                    }
                    var merged = item.verdict().merge(known.get(item.name()));
                    if (!merged.equals(known.get(item.name()))) {
                        known.put(item.name(), merged);
                        grew = true;
                    }
                }
                if (grew && round > items.size() + 2) {
                    maskAll = true;
                }
            }
            aliases = outer;
            return items;
        }

        private List<Item> readItems(int from, int to, int depth) {
            var items = new ArrayList<Item>();
            int start = from;
            int i = from;
            while (i <= to) {
                if (i == to || (t.get(i).depth() == depth && t.get(i).sym(","))) {
                    if (start < i) {
                        items.add(item(start, i, depth));
                    } else if (i < to || items.isEmpty()) {
                        maskAll = true;
                    }
                    i++;
                    start = i;
                    continue;
                }
                var tok = t.get(i);
                if (tok.depth() == depth && (tok.word("SELECT") || tok.word("JOIN"))) {
                    maskAll = true;
                }
                i = tok.open() ? close[i] + 1 : i + 1;
            }
            return List.copyOf(items);
        }

        private Item item(int from, int to, int depth) {
            int star = starAt(from, to);
            if (star >= 0) {
                boolean row = star > from && rows.contains(t.get(star - 2).name());
                if (star > from && !row && (path(from, star - 1) != null
                        || aliases.containsKey(t.get(star - 2).name()))) {
                    // masked_column.*: its fields come back under names of their own.
                    maskAll = true;
                }
                starModifiers(star + 1, to, depth);
                return Item.STAR;
            }
            String name = null;
            int end = to;
            Set<String> unsure = null;
            var last = t.get(to - 1);
            if (to - from >= 3 && last.ident() && last.depth() == depth && word(to - 2, "AS")
                    && t.get(to - 2).depth() == depth) {
                name = last.name();
                end = to - 2;
            } else if (to - from >= 2 && last.ident() && last.depth() == depth
                    && !NOT_AN_ALIAS.contains(last.upper())) {
                var before = t.get(to - 2);
                if (before.close() || before.word("END") || before.type() == Type.STRING
                        || before.type() == Type.NUMBER) {
                    name = last.name();
                    end = to - 1;
                } else if (isPath(from, to - 1)) {
                    name = last.name();
                    end = to - 1;
                    if (to - from == 2 && before.type() == Type.WORD && path(from, to - 1) == null) {
                        // PRIOR ssn: a word that is no masked column, in front of one, may be an
                        // operator on it and not a column given an alias.
                        unsure = sources(to - 1, false);
                    }
                }
            }
            if (unsure != null) {
                var read = isPath(from, end) ? path(from, end) : mentions(from, end);
                return new Item(Verdict.computed(read == null ? unsure : add(unsure, read.sources())),
                        null, false);
            }
            if (isPath(from, end)) {
                return new Item(path(from, end), name != null ? name : t.get(end - 1).name(), false);
            }
            return new Item(mentions(from, end), name, false);
        }

        /** Index of the {@code *} of a {@code *} or {@code alias.*} item, or -1. */
        private int starAt(int from, int to) {
            if (sym(from, "*")) {
                return from;
            }
            int i = from;
            while (i + 2 < to && ident(i) && sym(i + 1, ".")) {
                if (sym(i + 2, "*")) {
                    return i + 2;
                }
                i += 2;
            }
            return -1;
        }

        /** EXCLUDE / EXCEPT, ILIKE, REPLACE and RENAME after a {@code *}. */
        private void starModifiers(int from, int to, int depth) {
            int i = from;
            while (i < to) {
                var tok = t.get(i);
                if (tok.word("EXCLUDE") || tok.word("EXCEPT")) {
                    i = sym(i + 1, "(") ? close[i + 1] + 1 : Math.max(i + 2, pathEnd(i + 1, to));
                } else if (tok.word("ILIKE") || tok.word("LIKE")) {
                    i += 2;
                } else if (tok.word("REPLACE") && sym(i + 1, "(")) {
                    renames(i + 2, close[i + 1], depth + 1, false);
                    i = close[i + 1] + 1;
                } else if (tok.word("RENAME") && sym(i + 1, "(")) {
                    renames(i + 2, close[i + 1], depth + 1, true);
                    i = close[i + 1] + 1;
                } else if (tok.word("RENAME")) {
                    rename(i + 1, to, true);
                    return;
                } else {
                    if (rawMention(i, to)) {
                        maskAll = true;
                    }
                    return;
                }
            }
        }

        private void renames(int from, int to, int depth, boolean columnOnly) {
            int start = from;
            for (int i = from; i <= to; ) {
                if (i == to || (t.get(i).depth() == depth && t.get(i).sym(","))) {
                    if (start < i) {
                        rename(start, i, columnOnly);
                    }
                    i++;
                    start = i;
                    continue;
                }
                i = t.get(i).open() ? close[i] + 1 : i + 1;
            }
        }

        /** {@code expression AS name}: the name now carries what the expression carries. */
        private void rename(int from, int to, boolean columnOnly) {
            boolean named = to - from >= 3 && ident(to - 1) && word(to - 2, "AS");
            if (!named || (columnOnly && !isPath(from, to - 2))) {
                if (rawMention(from, to)) {
                    maskAll = true;
                }
                return;
            }
            var verdict = isPath(from, to - 2) ? path(from, to - 2) : mentions(from, to - 2);
            if (verdict != null) {
                taint(t.get(to - 1).name(), verdict);
            }
        }

        /** {@code name}, {@code a.name}, {@code a.b.name}: nothing but identifiers and dots. */
        private boolean isPath(int from, int to) {
            if (from >= to || (to - from) % 2 == 0) {
                return false;
            }
            for (int i = from; i < to; i++) {
                var tok = t.get(i);
                if ((i - from) % 2 == 0 ? !tok.ident() || tok.dotted() : !tok.sym(".")) {
                    return false;
                }
            }
            return true;
        }

        private Verdict path(int from, int to) {
            var last = t.get(to - 1).name();
            var hit = tainted.get(last);
            if (to - from == 1) {
                var alias = aliases.get(last);
                hit = alias == null ? hit : alias.merge(hit);
                // A table's name or alias on its own is the whole row.
                var row = rows.contains(last) ? rowValue() : null;
                if (row != null) {
                    return Verdict.computed(hit == null ? row : add(row, hit.sources()));
                }
                if (hit != null) {
                    return hit;
                }
            } else if (hit != null) {
                return hit;
            }
            Set<String> found = null;
            for (int i = from; i < to - 1; i += 2) {
                var qualifier = tainted.get(t.get(i).name());
                if (qualifier != null) {
                    // A field of a masked column.
                    found = add(found, qualifier.sources());
                }
            }
            if (found != null) {
                return Verdict.computed(found);
            }
            for (int i = from; i < to; i += 2) {
                var name = t.get(i).name();
                if (reachesNestedMask(name, i)) {
                    return i == to - 1 ? Verdict.column(name) : Verdict.computed(Set.of(name));
                }
            }
            // A column the mapper would mask by this name keeps that mask under an alias.
            return carriedNames.contains(last) ? Verdict.column(last) : null;
        }

        /**
         * Whether the field path written after the column at {@code i} leads to, or stops above, a
         * masked nested field of it.
         */
        private boolean reachesNestedMask(String column, int i) {
            var paths = nested.get(column);
            if (paths == null) {
                return false;
            }
            var fields = new ArrayList<String>();
            for (int j = i + 1; fieldStep(j) && ident(j + 1); j += 2) {
                // A quoted name may hold a dot, which a reference cannot tell from nesting.
                fields.addAll(List.of(t.get(j + 1).name().split("\\.")));
            }
            return reachesNestedMask(column, fields);
        }

        /** The same for a column and the field names written after it, wherever they came from. */
        private boolean reachesNestedMask(String column, List<String> fields) {
            var paths = nested.get(column);
            if (paths == null) {
                return false;
            }
            // Names are compared in lower case here. Outside ASCII a server may fold two letters
            // into one where that does not, so such a name is not read as leaving the masked path.
            int known = 0;
            while (known < fields.size() && isAscii(fields.get(known))) {
                known++;
            }
            for (var path : paths) {
                int shared = Math.min(known, path.size());
                if (fields.subList(0, shared).equals(path.subList(0, shared))) {
                    return true;
                }
            }
            return false;
        }

        private static boolean isAscii(String name) {
            return name.chars().allMatch(c -> c < 0x80);
        }

        /** Whether the token at {@code j} steps from a column, or a field, into a field of it. */
        private boolean fieldStep(int j) {
            return sym(j, ".") || (COLON_PATHS && sym(j, ":"));
        }

        // ---- expressions ------------------------------------------------------------------------

        /** The masked columns an expression reads, as a computed verdict; null when it reads none. */
        private Verdict mentions(int from, int to) {
            Set<String> found = null;
            for (int i = from; i < to; ) {
                if (sym(i, "(") && isQuery(i)) {
                    // EXISTS says whether there are rows, as a predicate does. IN compares
                    // what the query returns, so its answer is computed from that, as = is.
                    if (!word(i - 1, "EXISTS")) {
                        found = add(found, carried(query(i + 1, close[i])));
                    }
                    i = close[i] + 1;
                    continue;
                }
                found = add(found, sources(i, false));
                i++;
            }
            return found == null ? null : Verdict.computed(found);
        }

        private Set<String> carried(Outputs outputs) {
            Set<String> found = null;
            for (var branch : outputs.branches()) {
                if (branch.items() == null) {
                    continue;
                }
                for (var item : branch.items()) {
                    if (item.star()) {
                        found = add(found, rowValue());
                    } else if (item.verdict() != null) {
                        found = add(found, item.verdict().sources());
                    }
                }
            }
            return found;
        }

        /**
         * The masked columns the token at {@code i} stands for, or null. With {@code raw} the token
         * is read without knowing the clause it is in, so a table's name in a FROM list is told
         * apart from a whole-row value by what precedes it.
         */
        private Set<String> sources(int i, boolean raw) {
            var tok = t.get(i);
            if (tok.sym("*")) {
                // alias.* is the row of that alias; a bare * is every row in reach.
                boolean otherRow = sym(i - 1, ".") && ident(i - 2)
                        && !rows.contains(t.get(i - 2).name());
                return wholeRowStar(i) && !otherRow ? rowValue() : null;
            }
            if (POSITIONAL_COLUMNS && tok.sym("$") && type(i + 1) == Type.NUMBER
                    && t.get(i + 1).start() == tok.end()) {
                return wholeRow();
            }
            if (DOUBLE_QUOTED_NAMES && tok.type() == Type.STRING && tok.text().length() > 2
                    && tok.text().startsWith("\"")) {
                var name = tok.text().substring(1, tok.text().length() - 1)
                        .toLowerCase(Locale.ROOT);
                var hit = tainted.get(name);
                if (hit != null) {
                    return hit.sources();
                }
                return reachesNestedMask(name, i) ? Set.of(name) : null;
            }
            if (!tok.ident()) {
                return null;
            }
            if (sym(i + 1, "(")) {
                return IDENTIFIER_CALL && tok.word("IDENTIFIER") ? namedByString(i + 2) : null;
            }
            if ((word(i - 1, "AS") && !inWithExpression[i]) || castType(i)
                    || (sym(i + 1, "=") && sym(i + 2, ">"))) {
                // An alias, a type name or an argument name.
                return null;
            }
            Set<String> found = null;
            for (var name : tok.dotted() ? tok.name().split("\\.") : new String[] {tok.name()}) {
                var hit = tainted.get(name);
                if (hit != null) {
                    found = add(found, hit.sources());
                }
            }
            if (!sym(i - 1, ".") && aliases.get(tok.name()) != null) {
                found = add(found, aliases.get(tok.name()).sources());
            }
            if (found == null && reachesNestedMask(tok.name(), i)) {
                // Also where the word before it is FROM: TRIM(BOTH FROM profile) reads a column.
                found = Set.of(tok.name());
            }
            if (found == null && rows.contains(tok.name()) && !sym(i - 1, ".") && !sym(i + 1, ".")
                    && !(raw && tablePosition(i))) {
                return rowValue();
            }
            return found;
        }

        /**
         * What {@code IDENTIFIER(…)} reads when its argument starts at {@code i}: the column a
         * string literal names, or — for a variable, or a literal that is not a plain dotted
         * name — whatever a row can hold. Every part of the name is looked up, because the masked
         * column may be the last part ({@code 'users.ssn'}) or one before it, with a field of it
         * after ({@code 'profile.ssn'}).
         */
        private Set<String> namedByString(int i) {
            if (type(i) != Type.STRING || !sym(i + 1, ")")) {
                return wholeRow();
            }
            var names = namesIn(t.get(i).text());
            if (names.isEmpty()) {
                return wholeRow();
            }
            Set<String> found = null;
            for (int n = 0; n < names.size(); n++) {
                var name = names.get(n);
                var hit = tainted.get(name);
                if (hit != null) {
                    found = add(found, hit.sources());
                }
                var alias = aliases.get(name);
                if (alias != null) {
                    found = add(found, alias.sources());
                }
                if (reachesNestedMask(name, names.subList(n + 1, names.size()))) {
                    // A column that holds a masked field, or a field of it on the way there.
                    found = add(found, Set.of(name));
                }
            }
            if (found == null && names.size() == 1 && rows.contains(names.get(0))) {
                // A table's name or alias on its own is the whole row.
                return rowValue();
            }
            return found;
        }

        /**
         * The lowercase names a string literal spells as a dotted path — however the literal is
         * quoted ({@code '…'}, {@code "…"}, {@code r'…'}, {@code $$…$$}) — or an empty list when
         * its text is anything but names, dots and identifier quotes.
         */
        private static List<String> namesIn(String literal) {
            int open = 0;
            while (open < literal.length() && Character.isLetter(literal.charAt(open))) {
                open++;
            }
            int quote = literal.startsWith("$$", open) ? 2 : 1;
            if (literal.length() < open + 2 * quote) {
                return List.of();
            }
            var body = literal.substring(open + quote, literal.length() - quote)
                    .replace("\"", "").replace("`", "");
            var names = new ArrayList<String>();
            for (var part : body.split("\\.", -1)) {
                var name = part.strip().toLowerCase(Locale.ROOT);
                if (name.isEmpty() || !name.chars().allMatch(
                        c -> Character.isLetterOrDigit(c) || c == '_' || c == '$')) {
                    return List.of();
                }
                names.add(name);
            }
            return names;
        }

        /** A {@code *} that stands for a row's columns: {@code f(*)}, {@code a.*}, {@code SELECT *}. */
        private boolean wholeRowStar(int i) {
            if (i == 0) {
                return true;
            }
            var before = t.get(i - 1);
            if (before.sym("(")) {
                return !word(i - 2, "COUNT");
            }
            // After an operand it multiplies; after anything else it stands for columns.
            return (before.type() == Type.SYMBOL && !before.close()) || before.word("SELECT")
                    || before.word("DISTINCT") || before.word("ALL") || before.word("STRUCT")
                    || before.word("VALUE");
        }

        private boolean castType(int i) {
            return sym(i - 1, "::") || (sym(i - 1, ":") && sym(i - 2, ":")
                    && t.get(i - 2).end() == t.get(i - 1).start());
        }

        /** Whether the identifier at {@code i} is a table's name or alias in a FROM list. */
        private boolean tablePosition(int i) {
            if (afterFromOrJoin(i)) {
                return true;
            }
            int before = word(i - 1, "AS") ? i - 2 : i - 1;
            if (before < 0) {
                return false;
            }
            return t.get(before).close() || (t.get(before).ident() && afterFromOrJoin(before));
        }

        private boolean afterFromOrJoin(int i) {
            int head = i;
            while (head >= 2 && sym(head - 1, ".") && ident(head - 2)) {
                head -= 2;
            }
            return word(head - 1, "FROM") || word(head - 1, "JOIN") || word(head - 1, "TABLE");
        }

        /**
         * Whether anything in {@code [from, to)} reads a masked column, a whole row or a whole
         * table — read flat, sub-queries included, for the places where a hit masks everything.
         */
        private boolean rawMention(int from, int to) {
            for (int i = from; i < to; i++) {
                if (sources(i, true) != null) {
                    return true;
                }
                // TABLE name and (FROM name) hand on a whole table.
                if (wholeRow() != null && ((word(i, "TABLE") && ident(i + 1))
                        || (sym(i, "(") && word(i + 1, "FROM")))) {
                    return true;
                }
            }
            return false;
        }

        /** Whether the group opening at {@code open} is a query and not an expression or a join. */
        private boolean isQuery(int open) {
            int end = close[open];
            int i = open + 1;
            if (i >= end) {
                return false;
            }
            var tok = t.get(i);
            if (tok.word("SELECT")) {
                return true;
            }
            if (tok.word("WITH")) {
                return ident(i + 1);
            }
            if (tok.word("FROM")) {
                return ident(i + 1) || sym(i + 1, "(");
            }
            if (tok.word("VALUES")) {
                return sym(i + 1, "(");
            }
            if (tok.word("TABLE")) {
                return ident(i + 1) && !sym(i + 2, "(");
            }
            if (tok.sym("(") && isQuery(i)) {
                int after = close[i] + 1;
                return after == end || endsQuery(after) || word(after, "UNION")
                        || word(after, "INTERSECT") || word(after, "EXCEPT") || word(after, "MINUS")
                        || (sym(after, "|") && sym(after + 1, ">"));
            }
            return false;
        }

        // ---- FROM -------------------------------------------------------------------------------

        /** Index of the clause that ends the FROM list starting at {@code from}. */
        private int fromEnd(int from, int to, int depth) {
            for (int i = from; i < to; ) {
                var tok = t.get(i);
                if (tok.depth() == depth && tok.type() == Type.WORD && startsClause(i, to)) {
                    return i;
                }
                i = tok.open() ? close[i] + 1 : i + 1;
            }
            return to;
        }

        /**
         * Whether the word at {@code i} starts a clause after the FROM list. A word that can also
         * be an alias only counts when what follows fits the clause, so a table aliased
         * {@code offset} does not hide the rest of the list.
         */
        private boolean startsClause(int i, int to) {
            var next = i + 1 < to ? t.get(i + 1) : null;
            if (next == null) {
                return false;
            }
            return switch (t.get(i).upper()) {
                case "WHERE", "HAVING", "QUALIFY", "LIMIT" -> !continuesFromList(next);
                case "OFFSET" -> !continuesFromList(next) && !word(i - 1, "WITH");
                case "GROUP", "ORDER", "CONNECT", "CLUSTER", "DISTRIBUTE", "SORT" -> next.word("BY");
                case "START" -> next.word("WITH");
                case "FETCH" -> next.word("FIRST") || next.word("NEXT");
                case "WINDOW" -> next.ident() && word(i + 2, "AS");
                default -> false;
            };
        }

        private static boolean continuesFromList(Tok next) {
            return next.sym(",") || next.sym(".") || next.sym(")") || next.word("JOIN")
                    || next.word("ON") || next.word("USING") || next.word("AS")
                    || (next.type() == Type.WORD && JOIN_WORDS.contains(next.upper()));
        }

        /**
         * Walks a FROM list: registers what derived tables name, collects the names a whole row
         * can go by, and masks everything when a masked value is fed to something that hands it on
         * under a name of its own — a table function, PIVOT, a column-list alias.
         */
        private void fromList(int from, int to, int depth) {
            boolean expectItem = true;
            boolean condition = false;
            itemSensitive = true;
            int i = from;
            while (i < to) {
                var tok = t.get(i);
                if (tok.depth() != depth) {
                    i++;
                    continue;
                }
                if (condition) {
                    // A join condition picks rows; it puts nothing in a column.
                    if (tok.sym(",") || tok.word("JOIN") || tok.word("LATERAL") || tok.word("PIVOT")
                            || tok.word("UNPIVOT") || tok.word("MATCH_RECOGNIZE")) {
                        condition = false;
                    } else {
                        i = tok.open() ? close[i] + 1 : i + 1;
                        continue;
                    }
                }
                if (tok.sym(",") || tok.word("JOIN")) {
                    expectItem = true;
                    i++;
                } else if (tok.word("ON")) {
                    condition = true;
                    i++;
                } else if ((tok.word("USING") || tok.word("MATCH_CONDITION")) && sym(i + 1, "(")) {
                    i = close[i + 1] + 1;
                } else if (tok.word("LATERAL") && word(i + 1, "VIEW")) {
                    i = lateralView(i + 2, to);
                } else if (tok.word("LATERAL")) {
                    expectItem = true;
                    i++;
                } else if (tok.word("SELECT") || tok.word("FROM") || tok.word("WHERE")
                        || tok.word("GROUP") || tok.word("HAVING")) {
                    maskAll = true;
                    return;
                } else if (expectItem && tok.type() == Type.WORD && JOIN_WORDS.contains(tok.upper())) {
                    i++;
                } else if (expectItem) {
                    expectItem = false;
                    i = fromItem(i, to, depth);
                } else if (tok.open()) {
                    if (rawMention(i + 1, close[i])) {
                        maskAll = true;
                    }
                    i = close[i] + 1;
                } else if (tok.ident() && sym(i + 1, "(")) {
                    if (names(i + 1) != null) {
                        // alias (a, b): the source's columns renamed by position.
                        if (itemSensitive && wholeRow() != null) {
                            maskAll = true;
                        }
                        if (itemSensitive) {
                            addRow(tok);
                        }
                    } else if (rawMention(i + 2, close[i + 1])) {
                        // PIVOT (…), SAMPLE (…), AT (…): fed a masked value.
                        maskAll = true;
                    }
                    i = close[i + 1] + 1;
                } else {
                    if (itemSensitive && tok.ident() && (aliasWord(i)
                            || !(tok.type() == Type.WORD && FROM_WORDS.contains(tok.upper())))) {
                        // The alias of a source that can hold a masked value.
                        addRow(tok);
                    }
                    i++;
                }
            }
        }

        /**
         * {@code LATERAL VIEW [OUTER] function(…) alias AS column, …}: the function's rows go by
         * new column names, so a masked argument masks everything. Returns the index after it.
         */
        private int lateralView(int i, int to) {
            if (word(i, "OUTER")) {
                i++;
            }
            int end = ident(i) ? pathEnd(i, to) : i;
            if (end >= to || !sym(end, "(")) {
                maskAll = true;
                return to;
            }
            if (rawMention(end + 1, close[end])) {
                maskAll = true;
            }
            i = close[end] + 1;
            if (i < to && ident(i) && !word(i, "AS") && !word(i, "LATERAL")) {
                i++;
            }
            if (word(i, "AS")) {
                i++;
                while (i < to && ident(i)) {
                    i++;
                    if (sym(i, ",") && ident(i + 1)) {
                        i++;
                    } else {
                        break;
                    }
                }
            }
            itemSensitive = false;
            return i;
        }

        /**
         * Whether the FROM-list keyword at {@code i} is used as a table's alias: written after
         * {@code AS}, or a word that is only a keyword in front of a bracket, which the caller has
         * ruled out, or in front of words that are not there.
         */
        private boolean aliasWord(int i) {
            var tok = t.get(i);
            if (word(i - 1, "AS")) {
                return !tok.word("OF");
            }
            if (BRACKETED_FROM_WORDS.contains(tok.upper())) {
                return true;
            }
            if (tok.word("VERSION") || tok.word("TIMESTAMP")) {
                return !(word(i + 1, "AS") && word(i + 2, "OF"));
            }
            return tok.word("OFFSET") && !word(i - 1, "WITH");
        }

        /** Whether a table of this name can hold a masked column. */
        private boolean sensitiveTable(Tok table) {
            var name = table.dotted()
                    ? table.name().substring(table.name().lastIndexOf('.') + 1)
                    : table.name();
            return maskedTables.contains(ANY_TABLE) || maskedTables.contains(ANY_ROW)
                    || maskedTables.contains(name) || name.indexOf('*') >= 0
                    || rows.contains(name);
        }

        /** Reads the FROM item at {@code i}; returns the index after it. */
        private int fromItem(int i, int to, int depth) {
            var tok = t.get(i);
            itemSensitive = true;
            if (tok.sym("(")) {
                int end = close[i];
                if (!isQuery(i)) {
                    fromList(i + 1, end, depth + 1);
                    itemSensitive = true;
                    return end + 1;
                }
                var outputs = query(i + 1, end);
                int next = end + 1;
                boolean explicit = word(next, "AS") && next < to;
                int alias = explicit ? next + 1 : next;
                List<String> columns = null;
                if (alias < to && ident(alias) && t.get(alias).depth() == depth
                        && (explicit || !FROM_WORDS.contains(t.get(alias).upper()))) {
                    addRow(t.get(alias));
                    next = alias + 1;
                    if (next < to && sym(next, "(")) {
                        columns = names(next);
                        if (columns != null) {
                            next = close[next] + 1;
                        }
                    }
                }
                register(outputs, columns);
                return next;
            }
            if (tok.word("VALUES")) {
                int next = i + 1;
                while (next < to && sym(next, "(")) {
                    if (rawMention(next + 1, close[next])) {
                        maskAll = true;
                    }
                    next = close[next] + 1;
                    if (sym(next, ",") && sym(next + 1, "(")) {
                        next++;
                    } else {
                        break;
                    }
                }
                itemSensitive = false;
                return next;
            }
            if (!tok.ident()) {
                return i + 1;
            }
            int end = pathEnd(i, to);
            if (end < to && sym(end, "(")) {
                // A table function hands its arguments on under names of its own.
                if (rawMention(end + 1, close[end])) {
                    maskAll = true;
                }
                itemSensitive = tok.word("TABLE") || tok.word("IDENTIFIER");
                return close[end] + 1;
            }
            if (end - i > 1 && rows.contains(tok.name())) {
                // alias.array_column as a source of its own: its elements go by a new name.
                for (int j = i + 2; j < end; j += 2) {
                    if (tainted.containsKey(t.get(j).name()) || reachesNestedMask(t.get(j).name(), j)
                            || carriedNames.contains(t.get(j).name())) {
                        maskAll = true;
                    }
                }
                if (ROW_ARRAY_SOURCES) {
                    // An array of the row, not a table: its elements are no row of a table.
                    itemSensitive = false;
                    return end;
                }
            }
            itemSensitive = sensitiveTable(t.get(end - 1));
            if (itemSensitive) {
                addRow(t.get(end - 1));
            }
            return end;
        }

        /** Index after the dotted path starting at {@code i}. */
        private int pathEnd(int i, int to) {
            int end = i + 1;
            while (end + 1 < to && sym(end, ".")) {
                if (ident(end + 1)) {
                    end += 2;
                } else if (sym(end + 1, ".") && end + 2 < to && ident(end + 2)) {
                    end += 3;
                } else {
                    break;
                }
            }
            return end;
        }

        /** The identifiers of a {@code (a, b, c)} list, or null when the group is anything else. */
        private List<String> names(int open) {
            int end = close[open];
            var names = new ArrayList<String>();
            for (int i = open + 1; i < end; i++) {
                boolean name = (i - open) % 2 == 1;
                if (name ? !ident(i) : !sym(i, ",")) {
                    return null;
                }
                if (name) {
                    names.add(t.get(i).name());
                }
            }
            return names.isEmpty() || (end - open) % 2 != 0 ? null : names;
        }

        // ---- pipe syntax ------------------------------------------------------------------------

        private int pipeAt(int from, int to, int depth) {
            for (int i = from; i + 1 < to; ) {
                var tok = t.get(i);
                if (tok.depth() == depth && tok.sym("|") && sym(i + 1, ">")
                        && t.get(i + 1).start() == tok.end()) {
                    return i;
                }
                i = tok.open() ? close[i] + 1 : i + 1;
            }
            return -1;
        }

        /**
         * Reads the pipe operators from {@code from} on. An operator that names a masked value —
         * to select, rename, extend or aggregate it — masks the whole result: the columns after a
         * pipe are not the select list's, so only names are left to go by.
         */
        private void pipes(int from, int to, int depth) {
            int i = from;
            while (i < to) {
                int start = i + 2;
                int next = pipeAt(start, to, depth);
                int end = next < 0 ? to : next;
                if (start >= end) {
                    maskAll = true;
                    return;
                }
                var operator = t.get(start);
                if (operator.word("AS")) {
                    if (ident(start + 1)) {
                        addRow(t.get(start + 1));
                    }
                } else if (operator.word("JOIN")
                        || (operator.type() == Type.WORD && JOIN_WORDS.contains(operator.upper()))) {
                    fromList(start, end, depth);
                } else if (!(operator.type() == Type.WORD && PASSIVE_PIPES.contains(operator.upper()))) {
                    if (rawMention(start, end)) {
                        maskAll = true;
                    }
                    if (ALIASED_PIPES.contains(operator.upper()) && ident(end - 1)
                            && (word(end - 2, "AS") || t.get(end - 2).close())) {
                        addRow(t.get(end - 1));
                    }
                }
                i = end;
            }
        }

        // ---- token access -----------------------------------------------------------------------

        private boolean word(int i, String keyword) {
            return i >= 0 && i < t.size() && t.get(i).word(keyword);
        }

        private boolean sym(int i, String symbol) {
            return i >= 0 && i < t.size() && t.get(i).sym(symbol);
        }

        private boolean ident(int i) {
            return i >= 0 && i < t.size() && t.get(i).ident();
        }

        private Type type(int i) {
            return i >= 0 && i < t.size() ? t.get(i).type() : Type.OTHER;
        }

        private static Set<String> add(Set<String> found, Set<String> more) {
            if (more == null) {
                return found;
            }
            var out = found == null ? new HashSet<String>() : new HashSet<>(found);
            out.addAll(more);
            return out;
        }
    }
}
