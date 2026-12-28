package com.bablsoft.accessflow.engine.cassandra;

import com.bablsoft.accessflow.core.api.EngineMessages;
import com.bablsoft.accessflow.core.api.RowSecurityClassification;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.engine.cassandra.CqlTokenizer.Kind;
import com.bablsoft.accessflow.engine.cassandra.CqlTokenizer.Token;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Applies resolved row-security predicates to a parsed {@link CqlStatement}. CQL is SQL-shaped, so
 * each matching {@link RowSecurityDirective} is ANDed into the statement's WHERE clause with its
 * comparison values bound as <em>named parameters</em> ({@code :af_rls_n}) — never
 * string-concatenated. Unlike the SQL/Couchbase engines, CQL cannot filter on an arbitrary column:
 * a predicate on a non-key column would require {@code ALLOW FILTERING} (a full-table scan the
 * proxy must never silently inject), and CQL's WHERE has no {@code !=} / {@code NOT IN}. So a
 * directive is spliced <em>only</em> when its column is a partition/clustering key of the target
 * table <em>and</em> its operator is one of {@code =, IN, <, <=, >, >=}; anything else (non-key
 * column, unsupported operator, empty/deny-all value list) fails closed with
 * {@link UnrewritableRowSecurityException} (HTTP 422) rather than running unfiltered. INSERT into a
 * policied table is rejected outright (Cassandra INSERT is an upsert), mirroring the MongoDB and
 * Couchbase engines.
 *
 * <p>A CQL WHERE clause is a flat list of relations joined by {@code AND} — there is no
 * {@code OR}, and the server rejects a parenthesised group of two relations — so the policy
 * relations are appended to the submitted ones with {@code AND}, without parentheses.
 *
 * <p>The rewrite constrains one table reference: the statement's target. A statement that names a
 * policied table anywhere else is refused, as is a DDL statement that reads a policied table's rows
 * ({@code CREATE MATERIALIZED VIEW … AS SELECT … FROM users}); other DDL is unaffected.
 */
class CassandraRowSecurityApplier {

    static final String PARAM_PREFIX = "af_rls_";

    /**
     * @param splicedColumns the key columns (canonical internal form) a policy relation was appended
     *                       on; the executor reads them to tell a server refusal of the appended
     *                       relation from any other
     */
    record Applied(String cql, Map<String, Object> parameters, Set<UUID> appliedPolicyIds,
                   Set<String> splicedColumns) {
    }

    /** CQL types whose order is that of the whole number a literal spells. */
    private static final Set<String> INTEGRAL_TYPES =
            Set.of("tinyint", "smallint", "int", "bigint", "varint");
    /** CQL types whose order is that of the UTF-8 bytes of the string a literal spells. */
    private static final Set<String> TEXT_TYPES = Set.of("text", "varchar", "ascii");

    /** Four decimal parts of 0 to 255, none padded with zeros. */
    private static final Pattern DOTTED_QUAD = Pattern.compile(
            "(?:(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])\\.){3}"
                    + "(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])");

    private final EngineMessages messages;

    CassandraRowSecurityApplier(EngineMessages messages) {
        this.messages = messages;
    }

    /** Applies the directives knowing which columns are key columns, but not their types. */
    Applied apply(CqlStatement statement, List<RowSecurityDirective> directives,
                  Set<String> keyColumns) {
        var types = new LinkedHashMap<String, String>();
        if (keyColumns != null) {
            keyColumns.forEach(key -> types.put(key, ""));
        }
        return apply(statement, directives, types);
    }

    /**
     * @param keyColumnTypes the target table's partition + clustering key columns (canonical
     *                       internal form) with their CQL type, resolved by the executor from the
     *                       live {@code CqlSession} metadata; the only columns a predicate may
     *                       safely target. A type is used only to compare a literal of the statement
     *                       with a range policy; an unknown one ({@code ""}) decides nothing.
     */
    Applied apply(CqlStatement statement, List<RowSecurityDirective> directives,
                  Map<String, String> keyColumnTypes) {
        var matching = matchingDirectives(statement, directives);
        var references = policiedReferences(statement, directives);
        if (statement.kind() == CqlStatementKind.DDL) {
            if (!references.isEmpty() && readsRows(statement)) {
                throw unrewritable(nameAt(statement, references.get(0)));
            }
            return unchanged(statement, Set.of());
        }
        if (matching.isEmpty()) {
            if (!references.isEmpty()) {
                throw unrewritable(nameAt(statement, references.get(0)));
            }
            return unchanged(statement, Set.of());
        }
        if (statement.kind() == CqlStatementKind.INSERT) {
            throw new UnrewritableRowSecurityException(messages.get(
                    "error.row_security_cassandra_insert_unsupported", targetName(statement)));
        }
        if (!isTargetOnly(statement, references)) {
            throw unrewritable(statement);
        }
        var keyByLower = keysByLowercase(keyColumnTypes == null ? Set.of() : keyColumnTypes.keySet());
        var parameters = new LinkedHashMap<String, Object>();
        var policyIds = new LinkedHashSet<UUID>();
        var spliced = new LinkedHashSet<String>();
        var fragments = new ArrayList<String>(matching.size());
        for (var directive : matching) {
            policyIds.add(directive.policyId());
            if (!heldBySubmittedRelation(statement, directive, keyByLower, keyColumnTypes)) {
                fragments.add(toFragment(directive, keyByLower, keyColumnTypes, parameters,
                        statement));
                spliced.add(keyByLower.get(directive.columnName().toLowerCase(Locale.ROOT)));
            }
        }
        if (fragments.isEmpty()) {
            // Every policy is a relation the statement already carries: nothing to add.
            return unchanged(statement, policyIds);
        }
        return new Applied(splice(statement, String.join(" AND ", fragments)),
                Map.copyOf(parameters), Set.copyOf(policyIds), Set.copyOf(spliced));
    }

    private static Applied unchanged(CqlStatement statement, Set<UUID> policyIds) {
        return new Applied(statement.sql(), Map.of(), Set.copyOf(policyIds), Set.of());
    }

    // ---- a relation the statement already carries -------------------------------------------------

    /**
     * Whether the statement's own WHERE already holds the policy. CQL allows one relation per
     * column once an equality is involved, so {@code WHERE tenant = 'acme' AND id = 1} cannot take
     * a second relation on {@code tenant} — and an UPDATE or DELETE has to name its whole primary
     * key, so under a policy on a key column every one of them was refused by the server.
     *
     * <p>The statement has to restrict the policy column with one {@code =} or {@code IN} over
     * literals. An {@code =} or {@code IN} policy is held when every literal is a value the policy
     * allows. A range policy is held when every literal lies inside the range, which is decided
     * only for a column type whose order is known exactly here: a whole-number type, compared as
     * numbers, and a text type, compared by UTF-8 bytes as the server does. Literals outside the
     * policy name rows it excludes, and the statement is refused.
     *
     * <p>A range relation of the statement under a range policy is read by
     * {@link #heldBySubmittedBound}. Anything else is left to the splice, as before: another
     * relation on the column (a function, a tuple), or a range policy on a column of any other
     * type. The server refuses the second relation there, and the executor reports that refusal as
     * a row-security one.
     */
    private boolean heldBySubmittedRelation(CqlStatement statement, RowSecurityDirective directive,
                                            Map<String, String> keyByLower,
                                            Map<String, String> keyColumnTypes) {
        var canonical = keyByLower.get(directive.columnName().toLowerCase(Locale.ROOT));
        if (canonical == null || directive.values().isEmpty()) {
            return false;
        }
        var operator = directive.operator();
        boolean equality = operator == RowSecurityOperator.EQUALS || operator == RowSecurityOperator.IN;
        if (!equality && !isRange(operator)) {
            return false;
        }
        var literals = submittedLiterals(statement, canonical);
        if (literals == null) {
            return !equality && heldBySubmittedBound(statement, operator,
                    String.valueOf(directive.values().get(0)), canonical,
                    keyColumnTypes.get(canonical));
        }
        var cqlType = keyColumnTypes.get(canonical);
        if (equality && isAddressOrBytes(cqlType)) {
            // A policy value that is no value of the column holds nothing, here as in the splice.
            directive.values().forEach(value -> typed(value, cqlType, statement, canonical));
        }
        Boolean inside = equality
                ? Boolean.valueOf(allowedValues(directive).stream()
                        .map(value -> spelling(value, cqlType)).toList()
                        .containsAll(literals.stream()
                                .map(literal -> spelling(literal.value(), cqlType)).toList()))
                : insideRange(literals, operator, String.valueOf(directive.values().get(0)),
                        cqlType);
        if (inside == null) {
            return false;
        }
        if (!inside) {
            throw unrewritable(statement);
        }
        return true;
    }

    /**
     * One value as an {@code inet} or {@code blob} column reads it, so that two spellings of it
     * compare equal ({@code 0xCAFE} and {@code 0xcafe}, {@code ::1} and {@code 0:0:0:0:0:0:0:1});
     * the text itself for any other type, and for text that is no value of the type.
     */
    private static boolean isAddressOrBytes(String cqlType) {
        return cqlType != null
                && (cqlType.equalsIgnoreCase("inet") || cqlType.equalsIgnoreCase("blob"));
    }

    private static String spelling(String text, String cqlType) {
        var type = cqlType == null ? "" : cqlType.toLowerCase(Locale.ROOT);
        try {
            return switch (type) {
                case "inet" -> toAddress(text).getHostAddress();
                case "blob" -> "0x" + HexFormat.of().formatHex(toBytes(text));
                default -> text;
            };
        } catch (IllegalArgumentException ex) {
            return text;
        }
    }

    /**
     * Whether a range relation of the statement on the policy column already holds a range policy.
     * CQL takes one relation per bound, so beside {@code ts < 3} the policy's {@code ts < 5} could
     * not be added and the server refused the statement — though every row it names is one the
     * policy allows. The policy is held when the statement's own bound on the same side is at
     * least as tight, decided for the column types {@link #insideRange} compares. A looser bound
     * names rows the policy excludes and cannot be tightened here: the statement is refused. A
     * bound on the other side, or none, leaves the policy to the splice.
     */
    private boolean heldBySubmittedBound(CqlStatement statement, RowSecurityOperator operator,
                                         String policyBound, String column, String cqlType) {
        var bounds = submittedBounds(statement, column);
        if (bounds == null) {
            return false;
        }
        var type = cqlType == null ? "" : cqlType.toLowerCase(Locale.ROOT);
        boolean integral = INTEGRAL_TYPES.contains(type);
        if (!integral && !TEXT_TYPES.contains(type)) {
            return false;
        }
        boolean held = false;
        for (var bound : bounds) {
            if (isUpper(bound.operator()) != isUpper(operator)) {
                continue;
            }
            Integer order = integral
                    ? compareIntegers(bound.literal(), policyBound)
                    : compareText(bound.literal(), policyBound);
            if (order == null) {
                return false;
            }
            boolean strictPolicy = operator == RowSecurityOperator.LESS_THAN
                    || operator == RowSecurityOperator.GREATER_THAN;
            boolean strictBound = bound.operator() == RowSecurityOperator.LESS_THAN
                    || bound.operator() == RowSecurityOperator.GREATER_THAN;
            // Towards the policy's side of its bound; on the bound itself only when the policy
            // includes it or the statement leaves it out.
            int towards = isUpper(operator) ? -order : order;
            if (towards < 0 || (towards == 0 && strictPolicy && !strictBound)) {
                throw relationRefused(statement, column);
            }
            held = true;
        }
        return held;
    }

    private static boolean isUpper(RowSecurityOperator operator) {
        return operator == RowSecurityOperator.LESS_THAN
                || operator == RowSecurityOperator.LESS_THAN_OR_EQUAL;
    }

    private static boolean isRange(RowSecurityOperator operator) {
        return operator == RowSecurityOperator.LESS_THAN
                || operator == RowSecurityOperator.LESS_THAN_OR_EQUAL
                || operator == RowSecurityOperator.GREATER_THAN
                || operator == RowSecurityOperator.GREATER_THAN_OR_EQUAL;
    }

    private static Set<String> allowedValues(RowSecurityDirective directive) {
        var allowed = new LinkedHashSet<String>();
        if (directive.operator() == RowSecurityOperator.EQUALS) {
            allowed.add(String.valueOf(directive.values().get(0)));
        } else {
            directive.values().forEach(value -> allowed.add(String.valueOf(value)));
        }
        return allowed;
    }

    /**
     * Whether every literal satisfies {@code column <operator> bound}, or {@code null} when that
     * cannot be decided exactly: the column type is not one compared here, or a literal or the
     * bound is not written the way that type is.
     */
    private static Boolean insideRange(List<Literal> literals, RowSecurityOperator operator,
                                       String bound, String cqlType) {
        var type = cqlType == null ? "" : cqlType.toLowerCase(Locale.ROOT);
        boolean integral = INTEGRAL_TYPES.contains(type);
        if (!integral && !TEXT_TYPES.contains(type)) {
            return null;
        }
        boolean inside = true;
        for (var literal : literals) {
            Integer order = integral ? compareIntegers(literal, bound) : compareText(literal, bound);
            if (order == null) {
                return null;
            }
            inside &= switch (operator) {
                case LESS_THAN -> order < 0;
                case LESS_THAN_OR_EQUAL -> order <= 0;
                case GREATER_THAN -> order > 0;
                default -> order >= 0;
            };
        }
        return inside;
    }

    private static Integer compareIntegers(Literal literal, String bound) {
        if (literal.quoted() || !isDigits(literal.value()) || !isSignedDigits(bound)) {
            return null;
        }
        return new BigInteger(literal.value()).compareTo(new BigInteger(bound));
    }

    private static boolean isSignedDigits(String text) {
        return isDigits(text.startsWith("-") ? text.substring(1) : text);
    }

    private static boolean isDigits(String text) {
        return !text.isEmpty() && text.chars().allMatch(c -> c >= '0' && c <= '9');
    }

    /** The order of two strings as a text column holds them: by UTF-8 bytes, unsigned. */
    private static Integer compareText(Literal literal, String bound) {
        if (!literal.quoted()) {
            return null;
        }
        return Integer.signum(Arrays.compareUnsigned(
                literal.value().getBytes(StandardCharsets.UTF_8),
                bound.getBytes(StandardCharsets.UTF_8)));
    }

    /** A literal of the statement: the value it spells, and whether it is written as a string. */
    private record Literal(String value, boolean quoted) {
    }

    /**
     * The literals the statement's WHERE compares {@code column} with through its one {@code =} or
     * {@code IN} relation on it, or {@code null} when there is no such single relation.
     */
    private List<Literal> submittedLiterals(CqlStatement statement, String column) {
        var tokens = statement.tokens();
        int where = whereIndex(statement);
        if (where < 0) {
            return null;
        }
        int end = clauseStart(statement, where + 1, true);
        if (end == where + 1 || hasTopLevelOr(tokens, where + 1, end)) {
            return null;
        }
        List<Literal> found = null;
        int start = where + 1;
        for (int i = where + 1; i <= end; i++) {
            if (i < end && !(tokens.get(i).depth() == 0 && tokens.get(i).isWord("AND"))) {
                continue;
            }
            if (namesColumn(tokens.get(start), column)) {
                var literals = literalsOf(tokens, start + 1, i);
                if (literals == null || found != null) {
                    return null;
                }
                found = literals;
            }
            start = i + 1;
            if (start >= end) {
                break;
            }
        }
        return found;
    }

    /** A range relation of the statement: {@code column <operator> literal}. */
    private record Bound(RowSecurityOperator operator, Literal literal) {
    }

    /**
     * The range relations the statement's WHERE puts on {@code column}, each over one literal, or
     * {@code null} when there is none or the column is restricted in any other way as well.
     */
    private List<Bound> submittedBounds(CqlStatement statement, String column) {
        var tokens = statement.tokens();
        int where = whereIndex(statement);
        if (where < 0) {
            return null;
        }
        int end = clauseStart(statement, where + 1, true);
        if (end == where + 1 || hasTopLevelOr(tokens, where + 1, end)) {
            return null;
        }
        var found = new ArrayList<Bound>();
        int start = where + 1;
        for (int i = where + 1; i <= end; i++) {
            if (i < end && !(tokens.get(i).depth() == 0 && tokens.get(i).isWord("AND"))) {
                continue;
            }
            if (namesColumn(tokens.get(start), column)) {
                var bound = boundOf(tokens, start + 1, i);
                if (bound == null) {
                    return null;
                }
                found.add(bound);
            }
            start = i + 1;
            if (start >= end) {
                break;
            }
        }
        return found.isEmpty() ? null : found;
    }

    /** {@code < literal}, {@code <= literal}, {@code > literal} or {@code >= literal}, else {@code null}. */
    private static Bound boundOf(List<Token> tokens, int from, int to) {
        if (to - from < 2 || to - from > 3) {
            return null;
        }
        boolean upper = tokens.get(from).isSymbol("<");
        if (!upper && !tokens.get(from).isSymbol(">")) {
            return null;
        }
        boolean inclusive = to - from == 3;
        if (inclusive && !(tokens.get(from + 1).isSymbol("=")
                && tokens.get(from + 1).start() == tokens.get(from).end())) {
            return null;
        }
        var literal = literal(tokens.get(to - 1));
        if (literal == null) {
            return null;
        }
        RowSecurityOperator operator;
        if (upper) {
            operator = inclusive ? RowSecurityOperator.LESS_THAN_OR_EQUAL
                    : RowSecurityOperator.LESS_THAN;
        } else {
            operator = inclusive ? RowSecurityOperator.GREATER_THAN_OR_EQUAL
                    : RowSecurityOperator.GREATER_THAN;
        }
        return new Bound(operator, literal);
    }

    private static boolean namesColumn(Token token, String column) {
        return (token.kind() == Kind.WORD || token.kind() == Kind.QUOTED_IDENT)
                && token.depth() == 0 && token.identifier().equals(column);
    }

    /** The literals of {@code = literal} or {@code IN (literal, …)}, else {@code null}. */
    private static List<Literal> literalsOf(List<Token> tokens, int from, int to) {
        if (to - from == 2 && tokens.get(from).isSymbol("=")) {
            var literal = literal(tokens.get(from + 1));
            return literal == null ? null : List.of(literal);
        }
        if (to - from < 4 || !tokens.get(from).isWord("IN") || !tokens.get(from + 1).isSymbol("(")
                || !tokens.get(to - 1).isSymbol(")")) {
            return null;
        }
        var literals = new ArrayList<Literal>();
        for (int i = from + 2; i < to - 1; i++) {
            boolean separator = (i - from) % 2 == 1;
            if (separator) {
                if (!tokens.get(i).isSymbol(",")) {
                    return null;
                }
                continue;
            }
            var literal = literal(tokens.get(i));
            if (literal == null) {
                return null;
            }
            literals.add(literal);
        }
        // "IN (a, b,)" and "IN ()" end on a separator slot or hold nothing.
        return literals.isEmpty() || (to - 1 - (from + 2)) % 2 == 0 ? null : literals;
    }

    /** The value a string or number literal spells, or {@code null} for any other token. */
    private static Literal literal(Token token) {
        if (token.kind() == Kind.NUMBER) {
            return new Literal(token.text(), false);
        }
        if (token.kind() != Kind.STRING) {
            return null;
        }
        var text = token.text();
        if (text.length() >= 4 && text.startsWith("$$") && text.endsWith("$$")) {
            return new Literal(text.substring(2, text.length() - 2), true);
        }
        if (text.length() >= 2 && text.startsWith("'") && text.endsWith("'")) {
            return new Literal(text.substring(1, text.length() - 1).replace("''", "'"), true);
        }
        return null;
    }

    /** Index of the statement's one top-level WHERE behind its target, or -1 when it has none. */
    private int whereIndex(CqlStatement statement) {
        var tokens = statement.tokens();
        int whereIndex = -1;
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i).depth() == 0 && tokens.get(i).isWord("WHERE")) {
                if (whereIndex >= 0 || i < statement.targetIndex()) {
                    throw unrewritable(statement);
                }
                whereIndex = i;
            }
        }
        return whereIndex;
    }

    /**
     * Classify offline what {@link #apply} would do (issue AF-630) — <em>without</em> the key-column
     * set, which only a live {@code CqlSession} can supply.
     *
     * <p>Cassandra is the one engine that cannot always answer. Splicing succeeds only when the
     * directive's column is a partition or clustering key, and that is exactly the fact we lack
     * offline. So this reports only what is provable regardless of the key set — an INSERT into a
     * policied table, a deny-all directive, and an operator CQL cannot filter all fail closed no
     * matter which columns are keys — and returns {@link RowSecurityClassification#unknown} for the
     * remainder rather than guessing. An unknown answer is never "no impact".
     */
    RowSecurityClassification classify(String engineId, CqlStatement statement,
                                       List<RowSecurityDirective> directives) {
        var matching = matchingDirectives(statement, directives);
        var references = policiedReferences(statement, directives);
        if (statement.kind() == CqlStatementKind.DDL) {
            return !references.isEmpty() && readsRows(statement)
                    ? unrewritable(engineId, nameAt(statement, references.get(0)))
                    : RowSecurityClassification.notApplicable(engineId);
        }
        if (matching.isEmpty()) {
            return references.isEmpty()
                    ? RowSecurityClassification.notApplicable(engineId)
                    : unrewritable(engineId, nameAt(statement, references.get(0)));
        }
        if (statement.kind() == CqlStatementKind.INSERT) {
            return RowSecurityClassification.failClosed(engineId, messages.get(
                    "error.row_security_cassandra_insert_unsupported", targetName(statement)));
        }
        if (!isTargetOnly(statement, references) || !isSpliceable(statement)) {
            return unrewritable(engineId, targetName(statement));
        }
        for (var directive : matching) {
            if (failsClosedWhateverTheKeys(directive)) {
                return unrewritable(engineId, targetName(statement));
            }
        }
        return RowSecurityClassification.unknown(engineId, messages.get(
                "error.row_security_cassandra_keys_unknown", targetName(statement)));
    }

    private RowSecurityClassification unrewritable(String engineId, String table) {
        return RowSecurityClassification.failClosed(engineId, messages.get(
                "error.row_security_cassandra_unrewritable", table));
    }

    /** Whether {@link #splice} accepts the statement's shape — a question the keys do not enter. */
    private boolean isSpliceable(CqlStatement statement) {
        try {
            splice(statement, "");
            return true;
        } catch (UnrewritableRowSecurityException ex) {
            return false;
        }
    }

    /**
     * True when {@link #toFragment} would reject this directive for a reason independent of the key
     * columns: no values to bind (the deny-all signal), or an operator CQL cannot express without
     * {@code ALLOW FILTERING}.
     */
    private static boolean failsClosedWhateverTheKeys(RowSecurityDirective directive) {
        return directive.values().isEmpty()
                || directive.operator() == RowSecurityOperator.NOT_EQUALS
                || directive.operator() == RowSecurityOperator.NOT_IN
                || directive.operator() == RowSecurityOperator.IS_NULL;
    }

    // ---- predicate building -------------------------------------------------------------------

    private String toFragment(RowSecurityDirective directive, Map<String, String> keyByLower,
                              Map<String, String> keyColumnTypes, Map<String, Object> parameters,
                              CqlStatement statement) {
        var canonical = keyByLower.get(directive.columnName().toLowerCase(Locale.ROOT));
        if (canonical == null || directive.values().isEmpty()
                || directive.operator() == RowSecurityOperator.NOT_EQUALS
                || directive.operator() == RowSecurityOperator.NOT_IN) {
            // Non-key column, deny-all, or an operator CQL cannot express without ALLOW FILTERING.
            throw unrewritable(statement);
        }
        var column = escapeIdent(canonical);
        var paramName = PARAM_PREFIX + parameters.size();
        var values = new ArrayList<Object>(directive.values().size());
        for (var value : directive.values()) {
            values.add(typed(value, keyColumnTypes.get(canonical), statement, canonical));
        }
        return switch (directive.operator()) {
            case EQUALS -> bind(column, "=", paramName, values.get(0), parameters);
            case LESS_THAN -> bind(column, "<", paramName, values.get(0), parameters);
            case LESS_THAN_OR_EQUAL -> bind(column, "<=", paramName, values.get(0), parameters);
            case GREATER_THAN -> bind(column, ">", paramName, values.get(0), parameters);
            case GREATER_THAN_OR_EQUAL -> bind(column, ">=", paramName, values.get(0), parameters);
            case IN -> bind(column, "IN", paramName, List.copyOf(values), parameters);
            default -> throw unrewritable(statement);
        };
    }

    /**
     * The policy value as the Java type the driver encodes for the column. A policy holds its value
     * as text, and a simple statement is encoded by the value's Java type alone, so a string bound
     * to an {@code int} column reached the server as text and was refused. A value that is not text,
     * and a column type not listed here, are bound as they are. A value that cannot be read as the
     * column's type matches no row of it, and is refused.
     */
    private Object typed(Object value, String cqlType, CqlStatement statement, String column) {
        if (!(value instanceof String text) || cqlType == null) {
            return value;
        }
        try {
            return switch (cqlType.toLowerCase(Locale.ROOT)) {
                case "tinyint" -> Byte.valueOf(text);
                case "smallint" -> Short.valueOf(text);
                case "int" -> Integer.valueOf(text);
                case "bigint" -> Long.valueOf(text);
                case "varint" -> new BigInteger(text);
                case "decimal" -> new BigDecimal(text);
                case "float" -> Float.valueOf(text);
                case "double" -> Double.valueOf(text);
                case "boolean" -> toBoolean(text);
                case "uuid", "timeuuid" -> toUuid(text);
                case "timestamp" -> toInstant(text);
                case "date" -> LocalDate.parse(text);
                case "time" -> LocalTime.parse(text);
                case "inet" -> toAddress(text);
                case "blob" -> ByteBuffer.wrap(toBytes(text));
                default -> value;
            };
        } catch (IllegalArgumentException | DateTimeException ex) {
            throw new UnrewritableRowSecurityException(messages.get(
                    "error.row_security_cassandra_value_type", targetName(statement), column,
                    cqlType));
        }
    }

    private static Boolean toBoolean(String text) {
        if (text.equalsIgnoreCase("true") || text.equalsIgnoreCase("false")) {
            return Boolean.valueOf(text);
        }
        throw new IllegalArgumentException(text);
    }

    /** {@link UUID#fromString} also takes shortened groups; only the full form is read here. */
    private static UUID toUuid(String text) {
        if (text.length() != 36) {
            throw new IllegalArgumentException(text);
        }
        return UUID.fromString(text);
    }

    /**
     * An IPv4 or IPv6 address written out in full. A host name is no value of the column, and is
     * never looked up; an address with a zone ({@code fe80::1%eth0}) names an interface of this
     * machine. The JDK also reads shortened and zero-padded IPv4 ({@code 127.1},
     * {@code 010.0.0.1}), which parsers do not agree on, so only four plain decimal parts are
     * taken, and an IPv4 address written inside an IPv6 one is refused for the same reason.
     */
    private static InetAddress toAddress(String text) {
        int colon = text.lastIndexOf(':');
        var dotted = colon < 0 || text.indexOf('.') >= 0 ? text.substring(colon + 1) : null;
        if (text.indexOf('%') >= 0 || (dotted != null && !DOTTED_QUAD.matcher(dotted).matches())) {
            throw new IllegalArgumentException(text);
        }
        var address = InetAddress.ofLiteral(text);
        if (colon >= 0 && address instanceof Inet4Address) {
            // ::ffff:10.0.0.1 — the JDK reads it as the IPv4 address, another server may keep the
            // sixteen bytes. Which address the text means is not for the applier to settle.
            throw new IllegalArgumentException(text);
        }
        return address;
    }

    /** The bytes of a CQL blob constant: {@code 0x} and an even number of hexadecimal digits. */
    private static byte[] toBytes(String text) {
        if (!text.startsWith("0x") && !text.startsWith("0X")) {
            throw new IllegalArgumentException(text);
        }
        return HexFormat.of().parseHex(text.substring(2));
    }

    /** An ISO-8601 instant, or a whole number of milliseconds since the epoch. */
    private static Instant toInstant(String text) {
        return isSignedDigits(text) ? Instant.ofEpochMilli(Long.parseLong(text)) : Instant.parse(text);
    }

    private static String bind(String column, String operator, String paramName, Object value,
                               Map<String, Object> parameters) {
        parameters.put(paramName, value);
        return column + " " + operator + " :" + paramName;
    }

    private static String escapeIdent(String name) {
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

    // ---- WHERE splice ---------------------------------------------------------------------------

    /**
     * Appends {@code relations} to the statement's top-level WHERE clause, or adds one behind the
     * target table when there is none. Refuses a shape it cannot place the clause in for certain:
     * a WHERE keyword that is not the single one behind the target, an empty condition, an
     * {@code OR} in it, or a clause keyword that does not open a clause.
     */
    private String splice(CqlStatement statement, String relations) {
        var sql = statement.sql();
        var tokens = statement.tokens();
        int whereIndex = whereIndex(statement);
        if (whereIndex >= 0) {
            int tail = clauseStart(statement, whereIndex + 1, true);
            if (tail == whereIndex + 1 || hasTopLevelOr(tokens, whereIndex + 1, tail)) {
                throw unrewritable(statement);
            }
            int clauseEnd = offsetOf(tokens, tail);
            var submitted = sql.substring(tokens.get(whereIndex).end(), clauseEnd);
            return sql.substring(0, tokens.get(whereIndex).start())
                    + "WHERE " + submitted.strip() + lineBreak(submitted) + " AND " + relations
                    + " " + sql.substring(clauseEnd);
        }
        int insertAt = offsetOf(tokens, clauseStart(statement, statement.targetIndex() + 1, false));
        var head = sql.substring(0, insertAt);
        var separator = lineBreak(head).isEmpty() ? " " : "\n";
        return head.stripTrailing() + separator + "WHERE " + relations + " "
                + sql.substring(insertAt);
    }

    /**
     * {@code "\n"} when the whitespace a splice trims off the end of {@code text} held a line
     * break, else empty. A line comment runs to the end of its line, so anything appended to a line
     * that ends in one is commented out — the policy predicate included. Putting the break back
     * ends the comment first.
     */
    private static String lineBreak(String text) {
        for (int i = text.length() - 1; i >= 0 && Character.isWhitespace(text.charAt(i)); i--) {
            if (text.charAt(i) != ' ' && text.charAt(i) != '\t') {
                return "\n";
            }
        }
        return "";
    }

    /**
     * Index of the first depth-0 token at/after {@code from} that opens a clause behind WHERE, else
     * the token count. A keyword counts only where it is a clause start: {@code GROUP BY},
     * {@code ORDER BY}, {@code PER PARTITION LIMIT}, {@code LIMIT}, {@code ALLOW FILTERING},
     * {@code IF}, and ScyllaDB's {@code BYPASS CACHE} and (SELECT only) {@code USING TIMEOUT}.
     * {@code GROUP}, {@code PER} and {@code BYPASS} are not reserved, so on their own they are
     * column names and the scan moves on; a reserved one that does not open its clause is refused.
     *
     * @param inCondition scanning a WHERE condition, where UPDATE/DELETE allow no USING at all
     *                    (theirs sits in front of WHERE)
     */
    private int clauseStart(CqlStatement statement, int from, boolean inCondition) {
        var tokens = statement.tokens();
        for (int i = from; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.depth() != 0 || token.kind() != Kind.WORD) {
                continue;
            }
            var next = i + 1 < tokens.size() && tokens.get(i + 1).kind() == Kind.WORD
                    ? tokens.get(i + 1).value() : "";
            switch (token.value()) {
                case "LIMIT", "IF" -> {
                    return i;
                }
                case "ORDER" -> {
                    return requireClause(statement, i, next.equals("BY"));
                }
                case "ALLOW" -> {
                    return requireClause(statement, i, next.equals("FILTERING"));
                }
                case "USING" -> {
                    if (statement.kind() == CqlStatementKind.SELECT) {
                        return requireClause(statement, i, next.equals("TIMEOUT"));
                    }
                    if (inCondition) {
                        throw unrewritable(statement);
                    }
                }
                case "GROUP" -> {
                    if (next.equals("BY")) {
                        return i;
                    }
                }
                case "PER" -> {
                    if (next.equals("PARTITION")) {
                        return i;
                    }
                }
                case "BYPASS" -> {
                    if (next.equals("CACHE")) {
                        return i;
                    }
                }
                default -> {
                    // any other word belongs to the clause being scanned
                }
            }
        }
        return tokens.size();
    }

    /**
     * CQL has no {@code OR}. Should a server ever read one, a relation appended with {@code AND}
     * would bind to its last operand only — so it is refused rather than relied on.
     */
    private static boolean hasTopLevelOr(List<Token> tokens, int from, int to) {
        for (int i = from; i < to; i++) {
            if (tokens.get(i).depth() == 0 && tokens.get(i).isWord("OR")) {
                return true;
            }
        }
        return false;
    }

    private int requireClause(CqlStatement statement, int index, boolean opensClause) {
        if (!opensClause) {
            throw unrewritable(statement);
        }
        return index;
    }

    /** Source offset of the token at {@code index}, or the statement's end past the last one. */
    private static int offsetOf(List<Token> tokens, int index) {
        return index < tokens.size() ? tokens.get(index).start() : tokens.get(tokens.size() - 1).end();
    }

    // ---- directive matching ---------------------------------------------------------------------

    private static List<RowSecurityDirective> matchingDirectives(CqlStatement statement,
                                                                 List<RowSecurityDirective> directives) {
        var matching = new ArrayList<RowSecurityDirective>();
        if (directives == null || statement.target() == null) {
            return matching;
        }
        var table = statement.target().table().toLowerCase(Locale.ROOT);
        for (var directive : directives) {
            if (lastSegment(directive.tableRef()).equals(table)) {
                matching.add(directive);
            }
        }
        return matching;
    }

    /**
     * Token indexes of every identifier that names a policied table — bare or quoted, compared the
     * way {@link #matchingDirectives} compares, and not itself a qualifier ({@code users.x}). This
     * is deliberately independent of the parser's table extraction: the splice constrains the
     * target reference only, so any other mention of a policied table would go unfiltered. The cost
     * is that a column or alias spelled exactly like a policied table is refused too.
     */
    private static List<Integer> policiedReferences(CqlStatement statement,
                                                    List<RowSecurityDirective> directives) {
        var references = new ArrayList<Integer>();
        if (directives == null || directives.isEmpty()) {
            return references;
        }
        var policied = new LinkedHashSet<String>();
        for (var directive : directives) {
            policied.add(lastSegment(directive.tableRef()));
        }
        var tokens = statement.tokens();
        for (int i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            boolean identifier = token.kind() == Kind.WORD || token.kind() == Kind.QUOTED_IDENT;
            boolean qualifier = i + 1 < tokens.size() && tokens.get(i + 1).isSymbol(".");
            if (identifier && !qualifier
                    && policied.contains(token.identifier().toLowerCase(Locale.ROOT))) {
                references.add(i);
            }
        }
        return references;
    }

    private static boolean isTargetOnly(CqlStatement statement, List<Integer> references) {
        return references.size() == 1 && references.get(0) == statement.targetIndex();
    }

    /** A DDL statement with a row source: {@code CREATE MATERIALIZED VIEW … AS SELECT … FROM …}. */
    private static boolean readsRows(CqlStatement statement) {
        return statement.tokens().stream().anyMatch(t -> t.isWord("SELECT") || t.isWord("FROM"));
    }

    private static String nameAt(CqlStatement statement, int tokenIndex) {
        return statement.tokens().get(tokenIndex).identifier();
    }

    private static Map<String, String> keysByLowercase(Set<String> keyColumns) {
        var map = new LinkedHashMap<String, String>();
        if (keyColumns != null) {
            for (var key : keyColumns) {
                map.put(key.toLowerCase(Locale.ROOT), key);
            }
        }
        return map;
    }

    private static String lastSegment(String ref) {
        if (ref == null) {
            return "";
        }
        var normalized = ref.toLowerCase(Locale.ROOT).strip();
        int dot = normalized.lastIndexOf('.');
        return dot >= 0 ? normalized.substring(dot + 1) : normalized;
    }

    private static String targetName(CqlStatement statement) {
        return statement.target() == null ? "" : statement.target().normalized();
    }

    /** The refusal for a policy relation on {@code column} that the server did not accept. */
    UnrewritableRowSecurityException relationRefused(CqlStatement statement, String column) {
        return new UnrewritableRowSecurityException(messages.get(
                "error.row_security_cassandra_relation_refused", targetName(statement), column));
    }

    private UnrewritableRowSecurityException unrewritable(CqlStatement statement) {
        return unrewritable(targetName(statement));
    }

    private UnrewritableRowSecurityException unrewritable(String table) {
        return new UnrewritableRowSecurityException(messages.get(
                "error.row_security_cassandra_unrewritable", table));
    }
}
