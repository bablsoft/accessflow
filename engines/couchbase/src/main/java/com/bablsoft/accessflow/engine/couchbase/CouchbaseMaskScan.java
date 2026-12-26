package com.bablsoft.accessflow.engine.couchbase;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.engine.couchbase.CouchbaseMaskPlan.Mask;
import com.bablsoft.accessflow.engine.couchbase.SqlPlusPlusTokenizer.Kind;
import com.bablsoft.accessflow.engine.couchbase.SqlPlusPlusTokenizer.Token;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Follows a masked or restricted field through a SQL++ {@code SELECT}, so that
 * {@link CouchbaseResultMapper} masks it wherever the statement returns it and not only under its
 * own name — the engine's counterpart of the host's {@code StatementMaskAnalyzer}.
 *
 * <p>A field is identified by name, the last segment of a rule's reference, in whatever keyspace
 * the statement reads — as the mapper matches it. The segments before it may name a keyspace or
 * the parents of a nested field, and the scan cannot tell which. So a document that is taken
 * apart answers to every rule of the request. Only a document that is moved, whose field names
 * survive for the mapper to follow, asks which rules reach it: a reference with more segments
 * counts when one of them names a keyspace the statement reads (or the statement reads a source
 * the parser could not name), or is written in the statement as a path segment; a bare one
 * always counts. The scan reads the statement's structure (its {@code WITH} items,
 * set-operation branches, {@code FROM} terms, {@code LET} / {@code LETTING} / {@code GROUP BY}
 * bindings and select items) and decides each value expression:
 * <ul>
 *   <li>a path that ends in a masked field is that field, whatever it is called on the way out,
 *       and keeps the field's policy;</li>
 *   <li>anything else that names a masked field, or a name the statement gave one, is computed
 *       from it and becomes {@code ***};</li>
 *   <li>a document or sub-document that is moved keeps its field names, so the mapper follows
 *       them; one handed to a function that is not known to keep or ignore them, read through a
 *       computed field name, or taken apart by a {@code WITHIN} / {@code name:value} loop is
 *       {@code ***}.</li>
 * </ul>
 * A name that received a masked value is tracked for the whole statement, not per sub-query.
 * Predicates, {@code ORDER BY}, {@code HAVING}, join conditions and key hints are not read: they
 * return nothing. A statement the scan cannot take apart is masked whole, never refused —
 * unless it names no masked field and holds nothing that takes a document apart, when following
 * the field names is enough.
 */
final class CouchbaseMaskScan {

    private static final Logger log = LoggerFactory.getLogger(CouchbaseMaskScan.class);

    private static final Set<String> CLAUSES = Set.of("SELECT", "FROM", "LET", "WHERE", "GROUP",
            "LETTING", "HAVING", "WINDOW", "ORDER", "LIMIT", "OFFSET");
    private static final Set<String> SET_OPERATORS = Set.of("UNION", "INTERSECT", "EXCEPT");
    private static final Set<String> TRAILING_CLAUSES = Set.of("ORDER", "LIMIT", "OFFSET");
    /** Reserved, all four: a word the server takes as an alias must never be read as one. */
    private static final Set<String> JOIN_PREFIXES = Set.of("INNER", "LEFT", "RIGHT", "OUTER");
    private static final Set<String> JOIN_WORDS = Set.of("JOIN", "NEST", "UNNEST", "FLATTEN");
    private static final Set<String> RAW_WORDS = Set.of("RAW", "ELEMENT", "VALUE");

    /**
     * Reserved words that are never a field or an alias where an expression stands: the server
     * refuses them unquoted, so an unquoted one is not a reference.
     */
    private static final Set<String> KEYWORDS = Set.of("AND", "OR", "NOT", "IS", "NULL", "MISSING",
            "TRUE", "FALSE", "IN", "WITHIN", "LIKE", "BETWEEN", "CASE", "WHEN", "THEN", "ELSE",
            "END", "ANY", "EVERY", "SOME", "SATISFIES", "FOR", "AS", "DISTINCT", "ALL", "OVER",
            "EXISTS", "VALUED", "KNOWN", "UNKNOWN", "BY", "ASC", "DESC", "ARRAY", "FIRST",
            "OBJECT", "SELECT", "FROM", "WHERE", "GROUP", "HAVING", "ORDER", "LIMIT", "OFFSET",
            "LET", "LETTING", "UNION", "INTERSECT", "EXCEPT", "JOIN", "NEST", "UNNEST", "ON",
            "USE", "KEYS", "WITH", "RAW", "ELEMENT", "EXCLUDE");
    /** Words that end an expression, so that an identifier after one is an alias. */
    private static final Set<String> VALUE_WORDS =
            Set.of("END", "NULL", "MISSING", "TRUE", "FALSE");
    /** Words that end an expression and therefore are never an alias themselves. */
    private static final Set<String> NOT_AN_ALIAS = Set.of("END", "NULL", "MISSING", "TRUE",
            "FALSE", "VALUED", "KNOWN", "UNKNOWN", "ASC", "DESC", "AS", "ON", "USE", "USING",
            "WHERE", "LET", "LETTING", "GROUP", "HAVING", "WINDOW", "ORDER", "LIMIT", "OFFSET",
            "JOIN", "NEST", "UNNEST", "FLATTEN", "INNER", "LEFT", "RIGHT", "OUTER", "LATERAL",
            "UNION", "INTERSECT", "EXCEPT", "SELECT", "FROM", "WITH");

    /**
     * Functions whose result is a scalar that shows nothing of what is inside a document or an
     * array handed to them: given one they answer {@code NULL}, a count, a type or its key.
     */
    private static final Set<String> SCALAR_FUNCTIONS = Set.of(
            "UPPER", "LOWER", "LENGTH", "TRIM", "LTRIM", "RTRIM", "SUBSTR", "SUBSTR0", "SUBSTR1",
            "CONTAINS", "POSITION", "POSITION0", "POSITION1", "REPLACE", "REPEAT", "REVERSE",
            "TITLE", "INITCAP", "LPAD", "RPAD", "CONCAT", "REGEXP_CONTAINS", "REGEXP_LIKE",
            "REGEXP_POSITION", "REGEXP_POSITION0", "REGEXP_POSITION1", "REGEXP_REPLACE",
            "ABS", "CEIL", "FLOOR", "ROUND", "TRUNC", "SQRT", "POWER", "SIGN", "EXP", "LN", "LOG",
            "RANDOM", "PI", "TYPE", "TYPENAME", "ISARRAY", "ISATOM", "ISBOOLEAN", "ISNUMBER",
            "ISOBJECT", "ISSTRING", "IS_ARRAY", "IS_ATOM", "IS_BOOLEAN", "IS_NUMBER", "IS_OBJECT",
            "IS_STRING", "TONUMBER", "TO_NUMBER", "TOBOOLEAN", "TO_BOOLEAN", "NOW_STR",
            "NOW_MILLIS", "NOW_UTC", "CLOCK_STR", "CLOCK_MILLIS", "CLOCK_UTC", "DATE_ADD_STR",
            "DATE_ADD_MILLIS", "DATE_DIFF_STR", "DATE_DIFF_MILLIS", "DATE_FORMAT_STR",
            "DATE_PART_STR", "DATE_PART_MILLIS", "DATE_TRUNC_STR", "DATE_TRUNC_MILLIS", "MILLIS",
            "STR_TO_MILLIS", "MILLIS_TO_STR", "MILLIS_TO_UTC", "STR_TO_UTC", "COUNT", "COUNTN",
            "SUM", "AVG", "MEAN", "MEDIAN", "STDDEV", "VARIANCE", "ROW_NUMBER", "RANK",
            "DENSE_RANK", "PERCENT_RANK", "CUME_DIST", "NTILE", "META", "UUID", "ARRAY_LENGTH",
            "ARRAY_COUNT", "OBJECT_LENGTH", "OBJECT_NAMES", "SPLIT", "SUFFIXES", "ARRAY_CONTAINS",
            "ARRAY_POSITION", "ARRAY_SUM", "ARRAY_AVG", "ARRAY_BINARY_SEARCH", "ARRAY_RANGE",
            "IFINF", "IFNAN", "IFNANORINF", "DEGREES", "RADIANS", "SIN", "COS", "TAN", "ASIN",
            "ACOS", "ATAN", "ATAN2", "E", "WEEKDAY_STR", "WEEKDAY_MILLIS", "NOW_TZ", "NOW_LOCAL",
            "CLOCK_TZ", "CLOCK_LOCAL", "STR_TO_TZ", "MILLIS_TO_TZ", "MILLIS_TO_LOCAL",
            "MILLIS_TO_ZONE_NAME", "STR_TO_ZONE_NAME", "DURATION_TO_STR", "STR_TO_DURATION",
            "DATE_RANGE_STR", "DATE_RANGE_MILLIS");
    /** Functions that hand back what they were given, or part of it, with its field names. */
    private static final Set<String> NAME_KEEPING_FUNCTIONS = Set.of(
            "MIN", "MAX", "ARRAY_AGG", "IFNULL", "IFMISSING", "IFMISSINGORNULL", "COALESCE",
            "NVL", "NVL2", "GREATEST", "LEAST", "ARRAY_DISTINCT", "ARRAY_SORT", "ARRAY_REVERSE",
            "ARRAY_CONCAT", "ARRAY_FLATTEN", "FIRST_VALUE", "LAST_VALUE", "LAG", "LEAD",
            "ARRAY_MIN", "ARRAY_MAX", "NULLIF", "MISSINGIF", "NANIF", "TOARRAY", "TO_ARRAY",
            "TOOBJECT", "TO_OBJECT", "ARRAY_APPEND", "ARRAY_PREPEND", "ARRAY_PUT",
            "ARRAY_INSERT", "ARRAY_REMOVE", "ARRAY_REPLACE", "ARRAY_UNION", "ARRAY_INTERSECT",
            "ARRAY_EXCEPT", "ARRAY_REPEAT", "ARRAY_SYMDIFF", "ARRAY_MOVE", "ARRAY_SWAP",
            "ARRAY_IFNULL");

    /**
     * The language's other functions. A call to a name in none of the three lists is taken for a
     * function someone defined on the cluster, whose body the statement does not show.
     */
    private static final Set<String> OTHER_FUNCTIONS = Set.of(
            "STDDEV_POP", "STDDEV_SAMP", "VARIANCE_POP", "VARIANCE_SAMP", "VAR_POP", "VAR_SAMP",
            "NTH_VALUE", "RATIO_TO_REPORT", "ARRAY_STAR", "ARRAY_SYMDIFF1", "ARRAY_SYMDIFFN",
            "BITAND", "BITCLEAR", "BITNOT", "BITOR", "BITSET", "BITSHIFT", "BITTEST", "BITXOR",
            "ISBITSET", "DECODE", "NEGINFIF", "POSINFIF", "DECODE_JSON", "ENCODE_JSON",
            "ENCODED_SIZE", "JSON_DECODE", "JSON_ENCODE", "PAIRS", "POLY_LENGTH", "BASE64",
            "BASE64_ENCODE", "BASE64_DECODE", "DS_VERSION", "MIN_VERSION", "VERSION",
            "CURRENT_USERS", "NODE_NAME", "NODE_UUID", "LEN", "INFER_VALUE", "ABORT",
            "HASHBYTES", "FORMALIZE", "EXTRACTDDL", "ADVISOR", "CURL", "UNNEST_POSITION",
            "UNNEST_POS", "IDIV", "IMOD", "ROUND_EVEN", "OBJECT_ADD", "OBJECT_CONCAT",
            "OBJECT_FIELD", "OBJECT_INNER_PAIRS", "OBJECT_INNER_VALUES", "OBJECT_PAIRS",
            "OBJECT_PAIRS_NESTED", "OBJECT_PATHS", "OBJECT_PUT", "OBJECT_REMOVE",
            "OBJECT_RENAME", "OBJECT_REPLACE", "OBJECT_UNWRAP", "OBJECT_VALUES",
            "REGEXP_MATCHES", "REGEXP_SPLIT", "REGEX_CONTAINS", "REGEX_LIKE", "REGEX_MATCHES",
            "REGEX_POSITION", "REGEX_POSITION0", "REGEX_POSITION1", "REGEX_REPLACE",
            "REGEX_SPLIT", "SEARCH", "SEARCH_META", "SEARCH_SCORE", "CONCAT2", "MASK", "NGRAMS",
            "TOKENS", "URLENCODE", "URLDECODE", "MB_LENGTH", "MB_LPAD", "MB_LTRIM",
            "MB_POSITION", "MB_POSITION1", "MB_RPAD", "MB_RTRIM", "MB_SUBSTR", "MB_SUBSTR1",
            "MB_TRIM", "CONTAINS_TOKEN", "CONTAINS_TOKEN_LIKE", "CONTAINS_TOKEN_REGEXP",
            "HAS_TOKEN", "ISBINARY", "IS_BINARY", "TOATOM", "TO_ATOM", "TOSTRING", "TO_STRING",
            "VECTOR_DISTANCE", "APPROX_VECTOR_DISTANCE", "ISVECTOR", "IS_VECTOR", "SELF");

    private static final int MAX_PASSES = 256;

    private final CouchbaseStatement statement;
    private final List<Token> tokens;
    private final List<Rule> rules;

    // ---- what the statement binds -----------------------------------------------------------
    private final Map<Integer, Query> subqueries = new HashMap<>();
    private final List<Block> blocks = new ArrayList<>();
    private final List<Binding> bindings = new ArrayList<>();
    private final List<FromTerm> pathTerms = new ArrayList<>();
    /** Names the statement binds itself, as opposed to the name a keyspace is known by. */
    private final Set<String> boundNames = new HashSet<>();
    /** Alias → the collection it reads; {@code ""} when it is bound to more than one. */
    private final Map<String, String> keyspaceAliases = new HashMap<>();
    /** Names bound to something that is not one document of a keyspace. */
    private final Set<String> otherAliases = new HashSet<>();
    private final boolean[] keyspaceToken;

    // ---- what the rules protect in this statement -------------------------------------------
    /** The field of every rule: naming one is reading it, whatever keyspace the statement reads. */
    private final Set<String> protectedFields = new LinkedHashSet<>();
    /** The fields followed into a moved document: those of the rules that reach the statement. */
    private final Set<String> documentFields = new LinkedHashSet<>();
    /** Every segment written before a field: the path through one of them may lead to it. */
    private final Set<String> ancestors = new HashSet<>();
    private boolean anyDepth;

    // ---- what the scan finds ----------------------------------------------------------------
    private final Map<String, Val> names = new HashMap<>();
    private boolean unnamed;

    private CouchbaseMaskScan(CouchbaseStatement statement, List<Rule> rules) {
        this.statement = statement;
        this.tokens = statement.tokens();
        this.rules = rules;
        this.keyspaceToken = new boolean[tokens.size()];
        for (var rule : rules) {
            protectedFields.add(rule.field());
            ancestors.addAll(rule.qualifiers());
        }
    }

    /**
     * The plan for one statement. {@link CouchbaseMaskPlan#NONE} when no rule can concern it: the
     * request carries none, the statement returns no documents, or it reads no masked field and
     * moves no document.
     */
    static CouchbaseMaskPlan plan(CouchbaseStatement statement, List<String> restrictedColumns,
                                  List<ColumnMaskDirective> columnMasks) {
        var rules = Rule.parse(restrictedColumns, columnMasks);
        if (rules.isEmpty() || !statement.kind().isRead()) {
            return CouchbaseMaskPlan.NONE;
        }
        var scan = new CouchbaseMaskScan(statement, rules);
        try {
            return scan.run();
        } catch (Undecidable ex) {
            log.debug("Result masking does not take the statement apart: {}", ex.getMessage());
            return scan.undecided();
        } catch (RuntimeException ex) {
            // The statement parsed when it was submitted, so this is not expected; a result is
            // better masked than lost, and nothing can be shown to be clean.
            log.warn("Result masking could not follow the statement; masking every value: {}",
                    ex.toString());
            return scan.maskedWhole();
        }
    }

    private CouchbaseMaskPlan run() {
        var root = parseQuery(0, tokens.size());
        var top = new ArrayList<Block>();
        flatten(root, top);
        top.forEach(block -> block.top = true);
        bindLoopVariables();
        otherAliases.add("self");
        resolvePathTerms();
        resolveScope(true);
        settle();
        return assemble(root);
    }

    // ---- rules ------------------------------------------------------------------------------

    /**
     * One rule: the field it protects and the segments written before it.
     *
     * @param qualifiers the segments before the field — a keyspace path, the parents of a nested
     *                   field, or both
     * @param field      the last segment
     * @param directive  the masking policy, or {@code null} for a restricted-columns entry
     */
    private record Rule(List<String> qualifiers, String field, ColumnMaskDirective directive) {

        static List<Rule> parse(List<String> restrictedColumns,
                                List<ColumnMaskDirective> columnMasks) {
            var rules = new ArrayList<Rule>();
            if (columnMasks != null) {
                for (var directive : columnMasks) {
                    if (directive != null) {
                        add(directive.columnRef(), directive, rules);
                    }
                }
            }
            if (restrictedColumns != null) {
                for (var entry : restrictedColumns) {
                    add(entry, null, rules);
                }
            }
            return rules;
        }

        private static void add(String ref, ColumnMaskDirective directive, List<Rule> rules) {
            if (ref == null || ref.isBlank()) {
                return;
            }
            var segments = new ArrayList<String>();
            for (var segment : ref.trim().toLowerCase(Locale.ROOT).split("\\.")) {
                if (!segment.isBlank()) {
                    segments.add(segment.trim());
                }
            }
            if (!segments.isEmpty()) {
                rules.add(new Rule(List.copyOf(segments.subList(0, segments.size() - 1)),
                        segments.get(segments.size() - 1), directive));
            }
        }
    }

    /**
     * Which rules are followed by field name into a document this statement moves without naming
     * the field. A bare reference always is. One with qualifiers is when one of them is the
     * collection of a keyspace the statement reads, when the statement reads a row source the
     * parser could not name, or when one of them is written in the statement outside a keyspace
     * path — there it can only be the parent of a nested field. (A reference that is not is
     * still found where a moved document's path ends like it; the mapper sees to that.)
     */
    private void resolveScope(boolean structureKnown) {
        var collections = new HashSet<String>();
        boolean anyKeyspace = false;
        for (var reference : statement.referencedTables()) {
            if (CouchbaseQueryParser.ANY_KEYSPACE.equals(reference)) {
                anyKeyspace = true;
            } else {
                collections.add(reference.substring(reference.lastIndexOf('.') + 1)
                        .toLowerCase(Locale.ROOT));
            }
        }
        var written = new HashSet<String>();
        for (int i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.kind() == Kind.STRING && token.text().length() >= 2) {
                written.add(token.text().substring(1, token.text().length() - 1)
                        .toLowerCase(Locale.ROOT));
            } else if (ident(i) && !(structureKnown && keyspaceToken[i])) {
                written.add(name(i));
            }
        }
        documentFields.clear();
        for (var rule : rules) {
            boolean reaches = rule.qualifiers().isEmpty() || anyKeyspace;
            for (var qualifier : rule.qualifiers()) {
                reaches |= collections.contains(qualifier) || written.contains(qualifier);
            }
            if (reaches) {
                documentFields.add(rule.field());
                anyDepth |= rule.qualifiers().isEmpty();
            }
        }
    }

    // ---- structure --------------------------------------------------------------------------

    /** A statement shape the scan does not take apart. */
    private static final class Undecidable extends RuntimeException {

        private static final long serialVersionUID = 1L;

        Undecidable(String reason) {
            super(reason, null, false, false);
        }
    }

    /** One query: its {@code WITH} items are bindings, its terms set-operation branches. */
    private static final class Query {
        private final List<Object> terms = new ArrayList<>();
    }

    private enum Form { STAR, PATH_STAR, EXPRESSION }

    /**
     * One select item.
     *
     * @param start    first token of the expression (of the path, for {@code path.*})
     * @param end      one past its last token, the alias left out
     * @param alias    the alias, lower-cased, or {@code null}
     * @param explicit the alias was written with {@code AS}
     */
    private record Item(Form form, int start, int end, String alias, boolean explicit) {
    }

    private static final class Block {
        /** A branch of the statement itself: its select items are the result's own fields. */
        private boolean top;
        private boolean raw;
        private int rawStart;
        private int rawEnd;
        private final List<Item> items = new ArrayList<>();
        private final List<FromTerm> from = new ArrayList<>();
        private boolean hasLet;
    }

    private enum Source { KEYSPACE, PATH, EXPRESSION, SUBQUERY }

    private static final class FromTerm {
        private Source source;
        private String join;
        private int start;
        private int end;
        private String alias;
        private boolean aliased;
        private boolean namespaced;
        private Query query;
    }

    /**
     * A name the statement gives a value.
     *
     * @param query    the sub-query it is bound to, or {@code null} for an expression
     * @param elements the name stands for the elements of the value, not the value itself
     */
    private record Binding(String name, int start, int end, Query query, boolean elements) {
    }

    private Query parseQuery(int start, int end) {
        if (start >= end) {
            throw new Undecidable("empty query");
        }
        int depth = depth(start);
        int i = start;
        var query = new Query();
        if (word(i, "WITH")) {
            i++;
            if (word(i, "RECURSIVE") && !word(i + 1, "AS")) {
                i++;
            }
            while (true) {
                if (!ident(i) || !word(i + 1, "AS") || !sym(i + 2, "(")) {
                    throw new Undecidable("WITH item");
                }
                int close = groupEnd(i + 2);
                bindValue(name(i), i + 3, close, false);
                i = close + 1;
                if (i < end && sym(i, ",") && depth(i) == depth) {
                    i++;
                } else {
                    break;
                }
            }
        }
        int termStart = i;
        for (int j = i; j < end; j++) {
            if (depth(j) == depth && tokens.get(j).kind() == Kind.WORD
                    && SET_OPERATORS.contains(tokens.get(j).value()) && !sym(j - 1, ".")) {
                query.terms.add(parseTerm(termStart, j, depth));
                if (word(j + 1, "ALL") || word(j + 1, "DISTINCT")) {
                    j++;
                }
                termStart = j + 1;
            }
        }
        query.terms.add(parseTerm(termStart, end, depth));
        return query;
    }

    private Object parseTerm(int start, int end, int depth) {
        if (start >= end) {
            throw new Undecidable("empty set-operation branch");
        }
        if (word(start, "SELECT") || word(start, "FROM")) {
            return parseBlock(start, end, depth);
        }
        if (sym(start, "(")) {
            int close = groupEnd(start);
            int after = close + 1;
            if (after < end && !(tokens.get(after).kind() == Kind.WORD
                    && TRAILING_CLAUSES.contains(tokens.get(after).value()))) {
                throw new Undecidable("text after a parenthesised branch");
            }
            return parseQuery(start + 1, close);
        }
        throw new Undecidable("set-operation branch");
    }

    private Block parseBlock(int start, int end, int depth) {
        var marks = new ArrayList<Integer>();
        var seen = new HashSet<String>();
        for (int j = start; j < end; j++) {
            var token = tokens.get(j);
            if (token.depth() != depth || token.kind() != Kind.WORD
                    || !CLAUSES.contains(token.value()) || sym(j - 1, ".")) {
                continue;
            }
            if (token.value().equals("GROUP") && !word(j + 1, "BY")) {
                continue;
            }
            if (!seen.add(token.value())) {
                throw new Undecidable("clause written twice: " + token.value());
            }
            marks.add(j);
        }
        if (marks.isEmpty() || marks.get(0) != start || !seen.contains("SELECT")) {
            throw new Undecidable("clause order");
        }
        var block = new Block();
        blocks.add(block);
        for (int k = 0; k < marks.size(); k++) {
            int at = marks.get(k);
            int from = at + 1;
            int to = k + 1 < marks.size() ? marks.get(k + 1) : end;
            switch (tokens.get(at).value()) {
                case "SELECT" -> parseProjection(block, from, to, depth);
                case "FROM" -> parseFrom(block, from, to, depth);
                case "LET" -> {
                    block.hasLet = true;
                    parseLet(from, to, depth);
                }
                case "LETTING" -> parseLet(from, to, depth);
                case "GROUP" -> parseGroup(from + 1, to, depth);
                default -> { /* returns nothing: WHERE, HAVING, WINDOW, ORDER BY, LIMIT, OFFSET */ }
            }
        }
        return block;
    }

    private void parseProjection(Block block, int start, int end, int depth) {
        int i = start;
        if (word(i, "ALL") || word(i, "DISTINCT")) {
            i++;
        }
        if (i < end && tokens.get(i).kind() == Kind.WORD
                && RAW_WORDS.contains(tokens.get(i).value())) {
            i++;
            int stop = end;
            if (stop - i >= 3 && word(stop - 2, "AS") && depth(stop - 2) == depth
                    && ident(stop - 1)) {
                stop -= 2;
            }
            if (i >= stop) {
                throw new Undecidable("empty RAW projection");
            }
            block.raw = true;
            block.rawStart = i;
            block.rawEnd = stop;
            discover(i, stop);
            return;
        }
        for (var range : split(i, end, depth)) {
            block.items.add(parseItem(range[0], range[1], depth));
        }
    }

    private Item parseItem(int start, int end, int depth) {
        if (start >= end) {
            throw new Undecidable("empty select item");
        }
        if (sym(start, "*")) {
            return new Item(Form.STAR, start, start, null, false);
        }
        for (int j = start + 1; j + 1 < end; j++) {
            if (depth(j) == depth && sym(j, ".") && sym(j + 1, "*")) {
                discover(start, j);
                return new Item(Form.PATH_STAR, start, j, null, false);
            }
        }
        int stop = end;
        String alias = null;
        boolean explicit = false;
        if (end - start >= 3 && word(end - 2, "AS") && depth(end - 2) == depth && ident(end - 1)) {
            alias = name(end - 1);
            explicit = true;
            stop = end - 2;
        } else if (end - start >= 2 && aliasAt(end - 1, depth)) {
            alias = name(end - 1);
            stop = end - 1;
        }
        discover(start, stop);
        return new Item(Form.EXPRESSION, start, stop, alias, explicit);
    }

    /** An identifier that follows a complete expression at this depth: an alias without AS. */
    private boolean aliasAt(int i, int depth) {
        var token = tokens.get(i);
        if (token.depth() != depth || !ident(i)
                || (token.kind() == Kind.WORD && NOT_AN_ALIAS.contains(token.value()))) {
            return false;
        }
        var before = tokens.get(i - 1);
        if (before.depth() != depth) {
            return false;
        }
        return switch (before.kind()) {
            case STRING, NUMBER, PARAM, QUOTED_IDENT -> true;
            case SYMBOL -> before.isSymbol(")") || before.isSymbol("]") || before.isSymbol("}");
            case WORD -> VALUE_WORDS.contains(before.value())
                    || sym(i - 2, ".") || !KEYWORDS.contains(before.value());
        };
    }

    private void parseFrom(Block block, int start, int end, int depth) {
        int i = start;
        boolean first = true;
        while (i < end) {
            String join = "FROM";
            if (!first) {
                if (sym(i, ",")) {
                    join = ",";
                    i++;
                } else {
                    while (i < end && tokens.get(i).kind() == Kind.WORD
                            && JOIN_PREFIXES.contains(tokens.get(i).value())) {
                        i++;
                    }
                    if (i >= end || tokens.get(i).kind() != Kind.WORD
                            || !JOIN_WORDS.contains(tokens.get(i).value())) {
                        throw new Undecidable("FROM term separator");
                    }
                    join = tokens.get(i).value();
                    i++;
                }
            }
            if (word(i, "LATERAL")) {
                i++;
            }
            int termEnd = i;
            while (termEnd < end && !(depth(termEnd) == depth && startsFromTerm(termEnd))) {
                termEnd++;
            }
            block.from.add(parseFromTerm(i, termEnd, depth, join));
            i = termEnd;
            first = false;
        }
        if (block.from.isEmpty()) {
            throw new Undecidable("empty FROM");
        }
    }

    private boolean startsFromTerm(int i) {
        var token = tokens.get(i);
        return token.isSymbol(",") || (token.kind() == Kind.WORD && !sym(i - 1, ".")
                && (JOIN_PREFIXES.contains(token.value()) || JOIN_WORDS.contains(token.value())));
    }

    private FromTerm parseFromTerm(int start, int end, int depth, String join) {
        int modifiers = end;
        for (int j = start + 1; j < end; j++) {
            if (depth(j) == depth && (word(j, "ON") || word(j, "USE")) && !sym(j - 1, ".")) {
                modifiers = j;
                break;
            }
        }
        if (start >= modifiers) {
            throw new Undecidable("empty FROM term");
        }
        var term = new FromTerm();
        term.join = join;
        int stop = modifiers;
        if (modifiers - start >= 3 && word(modifiers - 2, "AS") && depth(modifiers - 2) == depth
                && ident(modifiers - 1)) {
            term.alias = name(modifiers - 1);
            stop = modifiers - 2;
        } else if (modifiers - start >= 2 && aliasAt(modifiers - 1, depth)) {
            term.alias = name(modifiers - 1);
            stop = modifiers - 1;
        }
        boolean expressionOnly = join.equals("UNNEST") || join.equals("FLATTEN");
        int a = start;
        int b = stop;
        while (b - a >= 2 && sym(a, "(") && groupEnd(a) == b - 1 && !startsQuery(a + 1)) {
            a++;
            b--;
        }
        if (b - a >= 2 && sym(a, "(") && groupEnd(a) == b - 1) {
            term.source = Source.SUBQUERY;
            term.query = parseQuery(a + 1, b - 1);
        } else if (!expressionOnly && keyspacePath(a, b)) {
            term.source = Source.PATH;
            term.namespaced = sym(a + 1, ":");
            pathTerms.add(term);
        } else {
            term.source = Source.EXPRESSION;
            discover(a, b);
        }
        term.start = a;
        term.end = b;
        if (term.alias == null) {
            // a path is known by its last segment, with or without a namespace before it
            if (term.source != Source.PATH && !simplePath(a, b)) {
                throw new Undecidable("FROM term without an alias");
            }
            term.alias = name(b - 1);
        } else {
            term.aliased = true;
            boundNames.add(term.alias);
        }
        if (term.source == Source.SUBQUERY) {
            otherAliases.add(term.alias);
            bindings.add(new Binding(term.alias, a, b, term.query, expressionOnly));
        } else if (term.source == Source.EXPRESSION) {
            otherAliases.add(term.alias);
            bindings.add(new Binding(term.alias, a, b, null, true));
        }
        return term;
    }

    /** {@code [namespace :] identifier (. identifier)*}, and nothing else. */
    private boolean keyspacePath(int start, int end) {
        int i = start;
        if (ident(i) && sym(i + 1, ":")) {
            i += 2;
        }
        return simplePath(i, end);
    }

    /**
     * A path in FROM is a keyspace unless it starts at a name the statement bound itself — an
     * outer alias, a LET variable, a WITH item — or at the name of a keyspace it reads, or goes
     * through a masked field: then it reads that value.
     */
    private void resolvePathTerms() {
        var keyspaceNames = new HashSet<String>();
        for (var term : pathTerms) {
            if (!term.aliased) {
                keyspaceNames.add(term.alias);
            }
        }
        for (var term : pathTerms) {
            int first = term.namespaced ? term.start + 2 : term.start;
            boolean belowAKeyspace = term.end - term.start > 1
                    && keyspaceNames.contains(name(first));
            if (!term.namespaced && (boundNames.contains(name(first)) || belowAKeyspace
                    || readsMaskedField(term))) {
                term.source = Source.EXPRESSION;
                otherAliases.add(term.alias);
                bindings.add(new Binding(term.alias, term.start, term.end, null, true));
                continue;
            }
            term.source = Source.KEYSPACE;
            for (int j = term.start; j < term.end; j++) {
                keyspaceToken[j] = true;
            }
            if (term.join.equals("NEST")) {
                // one row holds an array of the nested keyspace's documents
                otherAliases.add(term.alias);
                continue;
            }
            var collection = name(term.end - 1);
            var known = keyspaceAliases.putIfAbsent(term.alias, collection);
            if (known != null && !known.equals(collection)) {
                keyspaceAliases.put(term.alias, "");
            }
        }
    }

    private boolean readsMaskedField(FromTerm term) {
        for (int j = term.start; j < term.end; j += 2) {
            if (protectedFields.contains(name(j))) {
                return true;
            }
        }
        return false;
    }

    private void parseLet(int start, int end, int depth) {
        for (var range : split(start, end, depth)) {
            if (range[1] - range[0] < 3 || !ident(range[0]) || !sym(range[0] + 1, "=")) {
                throw new Undecidable("LET binding");
            }
            bindValue(name(range[0]), range[0] + 2, range[1], false);
        }
    }

    private void parseGroup(int start, int end, int depth) {
        int stop = end;
        for (int j = start; j + 2 < end; j++) {
            if (depth(j) == depth && word(j, "GROUP") && word(j + 1, "AS") && ident(j + 2)) {
                bindName(name(j + 2));
                stop = j;
                break;
            }
        }
        for (var range : split(start, stop, depth)) {
            int a = range[0];
            int b = range[1];
            if (b - a >= 3 && word(b - 2, "AS") && depth(b - 2) == depth && ident(b - 1)) {
                bindValue(name(b - 1), a, b - 2, false);
            } else if (b - a >= 2 && aliasAt(b - 1, depth)) {
                bindValue(name(b - 1), a, b - 1, false);
            }
        }
    }

    private void bindName(String name) {
        boundNames.add(name);
        otherAliases.add(name);
    }

    /** Binds a name to an expression, or to the sub-query the expression is. */
    private void bindValue(String name, int start, int end, boolean elements) {
        if (start >= end) {
            throw new Undecidable("empty binding");
        }
        bindName(name);
        int a = start;
        int b = end;
        while (b - a >= 2 && sym(a, "(") && groupEnd(a) == b - 1 && !startsQuery(a + 1)) {
            a++;
            b--;
        }
        if (startsQuery(a)) {
            bindings.add(new Binding(name, a, b, parseQuery(a, b), elements));
            return;
        }
        if (b - a >= 2 && sym(a, "(") && groupEnd(a) == b - 1) {
            bindings.add(new Binding(name, a, b, parseQuery(a + 1, b - 1), elements));
            return;
        }
        discover(a, b);
        bindings.add(new Binding(name, a, b, null, elements));
    }

    /** Parses every sub-query written in a value expression, so that its bindings are known. */
    private void discover(int start, int end) {
        for (int j = start; j < end; j++) {
            if (sym(j, "(") && startsQuery(j + 1)) {
                int close = groupEnd(j);
                subqueries.put(j, parseQuery(j + 1, close));
                j = close;
            }
        }
    }

    private boolean startsQuery(int i) {
        return word(i, "SELECT") || word(i, "FROM") || word(i, "WITH");
    }

    /** The ranges between the commas of {@code [start, end)} that sit at {@code depth}. */
    private List<int[]> split(int start, int end, int depth) {
        var ranges = new ArrayList<int[]>();
        int from = start;
        for (int j = start; j < end; j++) {
            if (depth(j) == depth && sym(j, ",")) {
                ranges.add(new int[]{from, j});
                from = j + 1;
            }
        }
        ranges.add(new int[]{from, end});
        return ranges;
    }

    /** Loop variables: {@code FOR v IN}, {@code ANY v IN}, {@code FOR name:value IN}. */
    private void bindLoopVariables() {
        for (int i = 1; i + 1 < tokens.size(); i++) {
            if (!ident(i) || !(word(i + 1, "IN") || word(i + 1, "WITHIN"))) {
                continue;
            }
            var before = tokens.get(i - 1);
            if (before.isWord("FOR") || before.isWord("ANY") || before.isWord("EVERY")
                    || before.isWord("SOME") || before.isSymbol(",")) {
                bindName(name(i));
            } else if (before.isSymbol(":") && ident(i - 2)) {
                bindName(name(i));
                bindName(name(i - 2));
            }
        }
    }

    // ---- values -----------------------------------------------------------------------------

    private enum Taint { CLEAN, DOCUMENT, FIELD, COMPUTED }

    /**
     * What a value expression carries.
     *
     * @param taint  {@code FIELD}: exactly one masked field, unchanged; {@code COMPUTED}:
     *               something made from masked fields; {@code DOCUMENT}: a document or
     *               sub-document whose field names are intact; {@code CLEAN}: none of those
     * @param fields the masked fields involved
     * @param hint   for {@code FIELD}, the collection the field was read from, when the path
     *               says so
     */
    private record Val(Taint taint, Set<String> fields, String hint) {

        static final Val CLEAN = new Val(Taint.CLEAN, Set.of(), null);
        static final Val DOCUMENT = new Val(Taint.DOCUMENT, Set.of(), null);

        static Val field(String field, String hint) {
            return new Val(Taint.FIELD, Set.of(field), hint);
        }

        static Val computed(Set<String> fields) {
            return new Val(Taint.COMPUTED, Set.copyOf(fields), null);
        }

        boolean masked() {
            return taint == Taint.FIELD || taint == Taint.COMPUTED;
        }

        Val asComputed() {
            return taint == Taint.FIELD ? computed(fields) : this;
        }

        Val join(Val other) {
            if (masked() && other.masked()) {
                if (taint == Taint.FIELD && other.taint == Taint.FIELD
                        && fields.equals(other.fields)) {
                    return Objects.equals(hint, other.hint)
                            ? this : new Val(Taint.FIELD, fields, null);
                }
                var all = new LinkedHashSet<>(fields);
                all.addAll(other.fields);
                return computed(all);
            }
            if (masked()) {
                return this;
            }
            if (other.masked()) {
                return other;
            }
            return taint == Taint.DOCUMENT || other.taint == Taint.DOCUMENT ? DOCUMENT : CLEAN;
        }
    }

    /** Runs every binding and select item until no name changes any more. */
    private void settle() {
        int passes = 0;
        boolean changed = true;
        while (changed) {
            if (++passes > MAX_PASSES) {
                throw new Undecidable("bindings never settled");
            }
            changed = false;
            for (var binding : bindings) {
                var value = binding.query() != null
                        ? queryValue(binding.query()) : value(binding.start(), binding.end());
                if (value.masked()) {
                    boolean whole = binding.query() == null && !binding.elements();
                    changed |= track(binding.name(), whole ? value : value.asComputed());
                }
            }
            for (var block : blocks) {
                if (block.raw) {
                    continue;
                }
                for (var item : block.items) {
                    if (item.form() == Form.EXPRESSION) {
                        changed |= settle(item, block.top);
                    }
                }
            }
        }
    }

    /**
     * A masked item gives its name to the mask. The one exception is a field the statement
     * returns itself under its own name: the mapper finds that by name, and tracking it would
     * mask every nested field of that name as well.
     */
    private boolean settle(Item item, boolean top) {
        var value = itemValue(item);
        boolean changed = false;
        if (value.masked()) {
            for (var name : outputNames(item)) {
                boolean itself = top && value.taint() == Taint.FIELD
                        && value.fields().contains(name);
                if (!itself) {
                    changed |= track(name, value);
                }
            }
            if (!item.explicit() && !ownName(item) && !unnamed) {
                unnamed = true;
                changed = true;
            }
        } else if (value.taint() == Taint.DOCUMENT && !ownName(item)) {
            for (var name : outputNames(item)) {
                changed |= otherAliases.add(name);
            }
        }
        return changed;
    }

    private boolean track(String name, Val value) {
        var known = names.get(name);
        var merged = known == null ? value : known.join(value);
        if (merged.equals(known)) {
            return false;
        }
        names.put(name, merged);
        return true;
    }

    private Val itemValue(Item item) {
        var value = value(item.start(), item.end());
        if (item.alias() != null && !item.explicit() && protectedFields.contains(item.alias())) {
            // had the last word not been an alias, it would have been part of the expression
            value = value.join(Val.computed(Set.of(item.alias())));
        }
        return value;
    }

    /** The names an item can come back under: its alias, else the last identifier in it. */
    private List<String> outputNames(Item item) {
        var out = new ArrayList<String>(2);
        if (item.alias() != null) {
            out.add(item.alias());
        }
        if (!item.explicit()) {
            int a = item.start();
            int b = item.end();
            while (b - a >= 2 && sym(a, "(") && groupEnd(a) == b - 1
                    && !subqueries.containsKey(a)) {
                a++;
                b--;
            }
            for (int j = b - 1; j >= a; j--) {
                if (reference(j) && depth(j) == depth(a)) {
                    out.add(name(j));
                    break;
                }
            }
        }
        return out;
    }

    /** A path returned under its own last segment. */
    private boolean ownName(Item item) {
        int a = item.start();
        int b = item.end();
        while (b - a >= 2 && sym(a, "(") && groupEnd(a) == b - 1) {
            a++;
            b--;
        }
        return simplePath(a, b) && (item.alias() == null || item.alias().equals(name(b - 1)));
    }

    private Val queryValue(Query query) {
        var result = Val.CLEAN;
        for (var term : query.terms) {
            if (term instanceof Query nested) {
                result = result.join(queryValue(nested));
                continue;
            }
            var block = (Block) term;
            if (block.raw) {
                result = result.join(value(block.rawStart, block.rawEnd).asComputed());
                continue;
            }
            for (var item : block.items) {
                switch (item.form()) {
                    case STAR -> result = result.join(Val.DOCUMENT);
                    case PATH_STAR -> {
                        var spread = value(item.start(), item.end());
                        result = result.join(spread.masked() ? spread.asComputed() : Val.DOCUMENT);
                    }
                    // a masked item of a sub-query is a field of its rows, followed by name
                    case EXPRESSION -> result = result.join(
                            itemValue(item).taint() == Taint.CLEAN ? Val.CLEAN : Val.DOCUMENT);
                }
            }
        }
        return result;
    }

    /** What the value expression {@code [start, end)} carries. */
    private Val value(int start, int end) {
        int a = start;
        int b = end;
        while (b - a >= 2 && sym(a, "(") && groupEnd(a) == b - 1) {
            var query = subqueries.get(a);
            if (query != null) {
                return queryValue(query);
            }
            a++;
            b--;
        }
        if (a >= b) {
            return Val.CLEAN;
        }
        if (simplePath(a, b)) {
            return pathValue(a, b);
        }
        Val named = null;
        for (int j = a; j < b; j++) {
            if (reference(j)) {
                var mark = markOf(name(j));
                if (mark != null) {
                    named = named == null ? mark.asComputed() : named.join(mark.asComputed());
                }
            }
        }
        return named != null ? named : general(a, b);
    }

    /** An identifier that can be a field or an alias: not a keyword, not a function name. */
    private boolean reference(int i) {
        if (!ident(i) || sym(i + 1, "(")) {
            return false;
        }
        var token = tokens.get(i);
        return token.kind() == Kind.QUOTED_IDENT || sym(i - 1, ".")
                || !KEYWORDS.contains(token.value());
    }

    /** {@code identifier (. identifier)*} at one depth, not starting at a keyword. */
    private boolean simplePath(int start, int end) {
        if (start >= end || (end - start) % 2 == 0 || !reference(start)) {
            return false;
        }
        int depth = depth(start);
        for (int j = start; j < end; j++) {
            boolean expected = (j - start) % 2 == 0 ? ident(j) : sym(j, ".");
            if (!expected || depth(j) != depth) {
                return false;
            }
        }
        return !sym(end, "(");
    }

    private Val pathValue(int start, int end) {
        var segments = new ArrayList<String>();
        for (int j = start; j < end; j += 2) {
            segments.add(name(j));
        }
        // below an alias that is one document of a keyspace, a segment is a field of it and
        // never a name the statement made up
        boolean ofKeyspace = keyspaceOnly(segments.get(0));
        for (int k = 0; k < segments.size(); k++) {
            var segment = segments.get(k);
            var mark = ofKeyspace && k > 0
                    ? (protectedFields.contains(segment) ? Val.field(segment, null) : null)
                    : markOf(segment);
            if (mark == null) {
                continue;
            }
            if (k < segments.size() - 1) {
                // a part of a masked value
                return mark.asComputed();
            }
            return ofKeyspace ? Val.field(segment, collectionOf(segments.get(0))) : mark;
        }
        return carriesDocument(segments) ? Val.DOCUMENT : Val.CLEAN;
    }

    /** What a name stands for: a masked field of that name, a name given a masked value, both. */
    private Val markOf(String name) {
        var mark = names.get(name);
        if (protectedFields.contains(name)) {
            var own = Val.field(name, null);
            mark = mark == null ? own : mark.join(own);
        }
        return mark;
    }

    private String collectionOf(String alias) {
        if (otherAliases.contains(alias)) {
            return null;
        }
        var collection = keyspaceAliases.get(alias);
        return collection == null || collection.isEmpty() ? null : collection;
    }

    private boolean keyspaceOnly(String alias) {
        return keyspaceAliases.containsKey(alias) && !otherAliases.contains(alias);
    }

    /** Whether the value at a path can hold a masked field somewhere inside it. */
    private boolean carriesDocument(List<String> segments) {
        var first = segments.get(0);
        if (anyDepth || otherAliases.contains(first)
                || (segments.size() == 1 && keyspaceAliases.containsKey(first))) {
            return true;
        }
        for (var segment : segments) {
            if (ancestors.contains(segment)) {
                return true;
            }
        }
        return false;
    }

    /**
     * What a document that is taken apart gives away: any masked field of the request. Its field
     * names are gone, so nothing can be followed, and the segments a rule is written with do not
     * say whether it is this keyspace's or a parent field's.
     */
    private Val everything() {
        return Val.computed(protectedFields);
    }

    /**
     * An expression that names no masked field: clean, a moved document, or — when a document
     * goes through something that does not keep its field names — computed.
     */
    private Val general(int start, int end) {
        var result = Val.CLEAN;
        boolean takenApart = false;
        for (int j = start; j < end; j++) {
            var token = tokens.get(j);
            if (token.kind() == Kind.SYMBOL) {
                boolean round = token.isSymbol("(");
                if (!round && !token.isSymbol("[") && !token.isSymbol("{")) {
                    continue;
                }
                int close = groupEnd(j);
                if (token.isSymbol("[") && sym(j - 1, ".")) {
                    // obj.[expression] reads the field the expression names
                    result = result.join(everything());
                }
                var query = round ? subqueries.get(j) : null;
                var inner = query != null ? queryValue(query) : general(j + 1, close);
                result = result.join(round && j > start ? called(j, inner) : inner);
                j = close;
                continue;
            }
            if (!ident(j) || sym(j + 1, "(") || sym(j - 1, ".")) {
                continue;
            }
            if (token.isWord("WITHIN") || (sym(j + 1, ":") && ident(j + 2)
                    && (word(j + 3, "IN") || word(j + 3, "WITHIN")))) {
                // both walk the values of an object, away from their names
                takenApart = true;
            }
            if (token.kind() == Kind.WORD && KEYWORDS.contains(token.value())) {
                continue;
            }
            var segments = new ArrayList<String>();
            segments.add(name(j));
            while (sym(j + 1, ".") && ident(j + 2)) {
                j += 2;
                segments.add(name(j));
            }
            if (carriesDocument(segments)) {
                result = result.join(Val.DOCUMENT);
            }
        }
        return takenApart && result.taint() == Taint.DOCUMENT ? everything() : result;
    }

    /** The value of the parenthesised group at {@code open}, given what is inside it. */
    private Val called(int open, Val inner) {
        int before = open - 1;
        var token = tokens.get(before);
        boolean function = ident(before) && (token.kind() == Kind.QUOTED_IDENT
                || sym(before - 1, ".") || !KEYWORDS.contains(token.value()));
        if (!function) {
            return inner;
        }
        var name = token.value().toUpperCase(Locale.ROOT);
        if (userDefined(before, name)) {
            // Its body is on the cluster, not in the statement: it can read any keyspace, a
            // masked field of one included, whatever it is handed.
            return everything();
        }
        if (NAME_KEEPING_FUNCTIONS.contains(name)) {
            return inner;
        }
        if (SCALAR_FUNCTIONS.contains(name)) {
            return inner.masked() ? inner : Val.CLEAN;
        }
        return inner.taint() == Taint.DOCUMENT ? everything() : inner;
    }

    /** A call the language does not define: one written with a path, or under an unknown name. */
    private boolean userDefined(int nameAt, String name) {
        return sym(nameAt - 1, ".") || !(SCALAR_FUNCTIONS.contains(name)
                || NAME_KEEPING_FUNCTIONS.contains(name) || OTHER_FUNCTIONS.contains(name));
    }

    // ---- the plan ---------------------------------------------------------------------------

    private CouchbaseMaskPlan assemble(Query root) {
        var top = new ArrayList<Block>();
        flatten(root, top);
        boolean pureStar = root.terms.size() == 1 && top.size() == 1 && !top.get(0).raw
                && top.get(0).items.size() == 1 && top.get(0).items.get(0).form() == Form.STAR
                && singleKeyspace(top.get(0));
        var columns = new LinkedHashMap<String, Val>();
        var opaque = new LinkedHashSet<String>();
        boolean isOpaque = false;
        boolean relocated = false;
        boolean spread = false;
        for (var block : top) {
            if (block.raw) {
                var value = value(block.rawStart, block.rawEnd);
                if (value.masked()) {
                    isOpaque = true;
                    opaque.addAll(value.fields());
                } else {
                    spread = true;
                    relocated |= value.taint() == Taint.DOCUMENT
                            && !inPlace(block.rawStart, block.rawEnd, block, true);
                }
                continue;
            }
            for (var item : block.items) {
                switch (item.form()) {
                    case STAR -> {
                        spread = true;
                        relocated |= !pureStar;
                    }
                    case PATH_STAR -> {
                        spread = true;
                        var value = value(item.start(), item.end());
                        if (value.masked()) {
                            isOpaque = true;
                            opaque.addAll(value.fields());
                        } else {
                            relocated |= value.taint() == Taint.DOCUMENT
                                    && !inPlace(item.start(), item.end(), block, true);
                        }
                    }
                    case EXPRESSION -> {
                        var value = itemValue(item);
                        if (value.masked()) {
                            for (var name : outputNames(item)) {
                                columns.merge(name, value, Val::join);
                            }
                        } else if (value.taint() == Taint.DOCUMENT) {
                            relocated |= !ownName(item)
                                    || !inPlace(item.start(), item.end(), block, false);
                        }
                    }
                }
            }
        }
        if (isOpaque) {
            return CouchbaseMaskPlan.opaque(policyIds(opaque));
        }
        var columnMasks = new LinkedHashMap<String, Mask>();
        columns.forEach((name, value) -> columnMasks.put(name, mask(value)));
        var nameMasks = new LinkedHashMap<String, Mask>();
        names.forEach((name, value) -> nameMasks.put(name, mask(value)));
        // a bare rule is matched by name at any depth already; only one written with a path can
        // miss a document that moved
        relocated &= rules.stream().anyMatch(rule -> !rule.qualifiers().isEmpty());
        if (columnMasks.isEmpty() && nameMasks.isEmpty() && !relocated && !unnamed) {
            return CouchbaseMaskPlan.NONE;
        }
        return new CouchbaseMaskPlan(true, false, false, pureStar, relocated, spread, unnamed,
                columnMasks, nameMasks, fieldMasks(), Set.of());
    }

    private void flatten(Query query, List<Block> out) {
        for (var term : query.terms) {
            if (term instanceof Query nested) {
                flatten(nested, out);
            } else {
                out.add((Block) term);
            }
        }
    }

    private boolean singleKeyspace(Block block) {
        return block.from.size() == 1 && !block.hasLet
                && block.from.get(0).source == Source.KEYSPACE
                && keyspaceOnly(block.from.get(0).alias);
    }

    /**
     * Whether a document-carrying path comes back where the mapper's own matching finds its
     * fields: a document of a keyspace or a part of it, not behind a name the statement made up.
     *
     * @param whole a lone alias counts, because the document's fields become the result's
     */
    private boolean inPlace(int start, int end, Block block, boolean whole) {
        int a = start;
        int b = end;
        while (b - a >= 2 && sym(a, "(") && groupEnd(a) == b - 1) {
            a++;
            b--;
        }
        if (!simplePath(a, b)) {
            return false;
        }
        var first = name(a);
        if (keyspaceOnly(first)) {
            return whole || b - a > 1;
        }
        return !keyspaceAliases.containsKey(first) && !otherAliases.contains(first)
                && singleKeyspace(block);
    }

    private Map<String, Mask> fieldMasks() {
        var out = new LinkedHashMap<String, Mask>();
        for (var field : documentFields) {
            out.put(field, resolve(field, null));
        }
        return out;
    }

    private Mask mask(Val value) {
        if (value.taint() == Taint.FIELD) {
            return resolve(value.fields().iterator().next(), value.hint());
        }
        return Mask.full(policyIds(value.fields()));
    }

    /**
     * The policy on a field: the one written for the collection the field was read from, else
     * one written with a qualifier, else a bare one — the mapper's own order. Policies of that
     * rank that disagree, and a restricted-columns entry, give {@code ***}.
     */
    private Mask resolve(String field, String hint) {
        var directives = rules.stream()
                .filter(rule -> rule.directive() != null && rule.field().equals(field)).toList();
        var chosen = hint == null ? List.<Rule>of()
                : directives.stream().filter(rule -> rule.qualifiers().contains(hint)).toList();
        if (chosen.isEmpty()) {
            chosen = directives.stream().filter(rule -> !rule.qualifiers().isEmpty()).toList();
        }
        if (chosen.isEmpty()) {
            chosen = directives;
        }
        var ids = new LinkedHashSet<UUID>();
        for (var rule : chosen) {
            if (rule.directive().policyId() != null) {
                ids.add(rule.directive().policyId());
            }
        }
        if (chosen.isEmpty()) {
            return Mask.full(ids);
        }
        var first = chosen.get(0).directive();
        for (var rule : chosen) {
            if (rule.directive().strategy() != first.strategy()
                    || !rule.directive().params().equals(first.params())) {
                return Mask.full(ids);
            }
        }
        return new Mask(first.strategy(), first.params(), ids);
    }

    private Set<UUID> policyIds(Set<String> fields) {
        var ids = new LinkedHashSet<UUID>();
        for (var rule : rules) {
            if (rule.directive() != null && rule.directive().policyId() != null
                    && fields.contains(rule.field())) {
                ids.add(rule.directive().policyId());
            }
        }
        return ids;
    }

    // ---- a statement the scan cannot take apart ---------------------------------------------

    /**
     * The structure is unknown, but when the statement names no masked field and holds nothing
     * that takes a document apart, a masked value can only leave inside a document, under its
     * own name: following the names is enough.
     */
    private CouchbaseMaskPlan undecided() {
        resolveScope(false);
        if (canTakeApart()) {
            return maskedWhole();
        }
        return new CouchbaseMaskPlan(true, false, false, false, true, true, false, Map.of(),
                Map.of(), fieldMasks(), Set.of());
    }

    private boolean canTakeApart() {
        for (int i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.isSymbol("[") && sym(i - 1, ".")) {
                return true;
            }
            if (!ident(i)) {
                continue;
            }
            if (token.isWord("WITHIN") || (sym(i + 1, ":") && ident(i + 2))) {
                return true;
            }
            boolean keyword = token.kind() == Kind.WORD && !sym(i - 1, ".")
                    && (KEYWORDS.contains(token.value()) || CLAUSES.contains(token.value()));
            if (sym(i + 1, "(")) {
                var function = token.value().toUpperCase(Locale.ROOT);
                if (!keyword && !SCALAR_FUNCTIONS.contains(function)
                        && !NAME_KEEPING_FUNCTIONS.contains(function)) {
                    return true;
                }
            } else if (!keyword && protectedFields.contains(name(i))) {
                return true;
            }
        }
        return false;
    }

    /** Every value {@code ***}; one column when the result's field names may come from data. */
    private CouchbaseMaskPlan maskedWhole() {
        var ids = new LinkedHashSet<UUID>();
        for (var rule : rules) {
            if (rule.directive() != null && rule.directive().policyId() != null) {
                ids.add(rule.directive().policyId());
            }
        }
        for (int i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            boolean spread = token.isSymbol("*") && sym(i - 1, ".");
            if (spread || (token.kind() == Kind.WORD && RAW_WORDS.contains(token.value())
                    && !sym(i - 1, "."))) {
                return CouchbaseMaskPlan.opaque(ids);
            }
        }
        return CouchbaseMaskPlan.maskingAll(ids);
    }

    // ---- tokens -----------------------------------------------------------------------------

    private boolean word(int i, String upper) {
        return i >= 0 && i < tokens.size() && tokens.get(i).isWord(upper);
    }

    private boolean sym(int i, String symbol) {
        return i >= 0 && i < tokens.size() && tokens.get(i).isSymbol(symbol);
    }

    private boolean ident(int i) {
        return i >= 0 && i < tokens.size() && (tokens.get(i).kind() == Kind.WORD
                || tokens.get(i).kind() == Kind.QUOTED_IDENT);
    }

    /** An identifier as rules are compared: lower-cased, backticks removed. */
    private String name(int i) {
        var token = tokens.get(i);
        return (token.kind() == Kind.QUOTED_IDENT ? token.value() : token.text())
                .toLowerCase(Locale.ROOT);
    }

    private int depth(int i) {
        return tokens.get(i).depth();
    }

    /** The index of the bracket that closes the one at {@code open}. */
    private int groupEnd(int open) {
        int depth = depth(open);
        for (int j = open + 1; j < tokens.size(); j++) {
            if (depth(j) == depth) {
                return j;
            }
        }
        throw new Undecidable("unclosed bracket");
    }
}
