package com.bablsoft.accessflow.engine.couchbase;

import com.bablsoft.accessflow.engine.couchbase.SqlPlusPlusTokenizer.Kind;
import com.bablsoft.accessflow.engine.couchbase.SqlPlusPlusTokenizer.Token;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Tells a function of the language from one somebody defined on the cluster. A user-defined
 * function's body is not in the statement: it can read any keyspace, so nothing the engine works
 * out from the statement's text — the keyspaces it reads, where a row-security predicate goes,
 * which result carries a masked field — covers what the call returns.
 *
 * <p>The server looks a name up among its own functions first, so a call is user-defined when its
 * name is not one of those, or when it is written with a path ({@code scope.fn(…)}), which only a
 * user-defined function is. The lists are the SQL++ function reference and reserved-word list of
 * Couchbase Server; a name missing from {@link #DOCUMENTED} or {@link #OTHER} is taken for a
 * user-defined function, never the reverse.
 */
final class CouchbaseFunctions {

    /** The functions of the SQL++ function reference, aliases included. */
    private static final Set<String> DOCUMENTED = Set.of(
            "ABORT", "ABS", "ACOS", "ANN_DISTANCE", "APPROX_VECTOR_DISTANCE", "ARRAY_AGG",
            "ARRAY_APPEND", "ARRAY_AVG", "ARRAY_BINARY_SEARCH", "ARRAY_CONCAT", "ARRAY_CONTAINS",
            "ARRAY_COUNT", "ARRAY_DISTINCT", "ARRAY_EXCEPT", "ARRAY_FLATTEN", "ARRAY_IFNULL",
            "ARRAY_INSERT", "ARRAY_INTERSECT", "ARRAY_LENGTH", "ARRAY_MAX", "ARRAY_MIN",
            "ARRAY_MOVE", "ARRAY_POSITION", "ARRAY_PREPEND", "ARRAY_PUT", "ARRAY_RANGE",
            "ARRAY_REMOVE", "ARRAY_REPEAT", "ARRAY_REPLACE", "ARRAY_REPLACE_EQUIVALENT",
            "ARRAY_REVERSE", "ARRAY_SORT", "ARRAY_STAR", "ARRAY_SUM", "ARRAY_SYMDIFF",
            "ARRAY_SYMDIFF1", "ARRAY_SYMDIFFN", "ARRAY_UNION", "ASIN", "ATAN", "ATAN2", "AVG",
            "BASE64", "BASE64_DECODE", "BASE64_ENCODE", "BITAND", "BITCLEAR", "BITNOT", "BITOR",
            "BITSET", "BITSHIFT", "BITTEST", "BITXOR", "CEIL", "CLOCK_LOCAL", "CLOCK_MILLIS",
            "CLOCK_STR", "CLOCK_TZ", "CLOCK_UTC", "COALESCE", "COMPRESS", "CONCAT", "CONCAT2",
            "CONTAINS", "CONTAINS_TOKEN", "CONTAINS_TOKEN_LIKE", "CONTAINS_TOKEN_REGEXP", "COS",
            "COUNT", "COUNTN", "CUME_DIST", "CURRENT_USERS", "DATE_ADD_MILLIS", "DATE_ADD_STR",
            "DATE_DIFF_MILLIS", "DATE_DIFF_STR", "DATE_FORMAT_STR", "DATE_PART_MILLIS",
            "DATE_PART_STR", "DATE_RANGE_MILLIS", "DATE_RANGE_STR", "DATE_TRUNC_MILLIS",
            "DATE_TRUNC_STR", "DECODE", "DECODE_JSON", "DECODE_VECTOR", "DEGREES", "DENSE_RANK",
            "DS_VERSION", "DURATION_TO_STR", "E", "ENCODED_SIZE", "ENCODE_JSON", "ENCODE_VECTOR",
            "EVALUATE", "EXP", "EXTRACTDDL", "FINDERR", "FIRST_VALUE", "FLATTEN_KEYS", "FLOOR",
            "FORMALISE", "FORMALIZE", "GREATEST", "HASHBYTES", "HAS_TOKEN", "IFINF", "IFMISSING",
            "IFMISSINGORNULL", "IFNAN", "IFNANORINF", "IFNULL", "IF_INF", "IF_NAN",
            "IF_NAN_OR_INF", "IMOD", "INF", "INITCAP", "ISARRAY", "ISATOM", "ISBITSET",
            "ISBOOLEAN", "ISNUMBER", "ISOBJECT", "ISSTRING", "ISVECTOR", "KNN_DISTANCE", "LAG",
            "LAST_VALUE", "LEAD", "LEAST", "LEN", "LENGTH", "LN", "LOG", "LOWER", "LPAD", "LTRIM",
            "MASK", "MAX", "MB_LENGTH", "MB_LPAD", "MB_POS", "MB_POS1", "MB_POSITION",
            "MB_POSITION1", "MB_RPAD", "MB_SUBSTR", "MB_SUBSTR1", "MEAN", "MEDIAN", "META",
            "MILLIS", "MILLIS_TO_LOCAL", "MILLIS_TO_STR", "MILLIS_TO_TZ", "MILLIS_TO_UTC",
            "MILLIS_TO_ZONE_NAME", "MIN", "MISSINGIF", "MOD", "NAN", "NANIF", "NAN_IF", "NEGINFIF",
            "NEGINF_IF", "NODE_NAME", "NODE_UUID", "NORMALISE_VECTOR", "NORMALIZE_VECTOR",
            "NOW_LOCAL", "NOW_MILLIS", "NOW_STR", "NOW_TZ", "NOW_UTC", "NTH_VALUE", "NTILE",
            "NULLIF", "NVL", "NVL2", "OBJECT_ADD", "OBJECT_CONCAT", "OBJECT_CONCAT2",
            "OBJECT_FIELD", "OBJECT_FILTER", "OBJECT_INNER_PAIRS", "OBJECT_INNER_VALUES",
            "OBJECT_LENGTH", "OBJECT_NAMES", "OBJECT_OUTER_PAIRS", "OBJECT_OUTER_VALUES",
            "OBJECT_PAIRS", "OBJECT_PAIRS_NESTED", "OBJECT_PATHS", "OBJECT_PUT", "OBJECT_REMOVE",
            "OBJECT_RENAME", "OBJECT_REPLACE", "OBJECT_TYPES", "OBJECT_TYPES_NESTED",
            "OBJECT_UNWRAP", "OBJECT_VALUES", "PAIRS", "PERCENT_RANK", "PI", "POLY_LENGTH", "POS",
            "POS1", "POSINFIF", "POSINF_IF", "POSITION", "POSITION1", "POWER", "RADIANS", "RANDOM",
            "RANK", "RATIO_TO_REPORT", "REDACT", "REGEXP_CONTAINS", "REGEXP_LIKE",
            "REGEXP_MATCHES", "REGEXP_POSITION", "REGEXP_REPLACE", "REGEXP_SPLIT",
            "REGEX_CONTAINS", "REGEX_LIKE", "REGEX_POSITION", "REGEX_REPLACE", "REPEAT", "REPLACE",
            "REVERSE", "ROUND", "ROW_NUMBER", "RPAD", "RTRIM", "SEARCH", "SEARCH_META",
            "SEARCH_SCORE", "SIGN", "SIN", "SPLIT", "SQRT", "STDDEV", "STDDEV_POP", "STDDEV_SAMP",
            "STR_TO_DURATION", "STR_TO_MILLIS", "STR_TO_TZ", "STR_TO_UTC", "STR_TO_ZONE_NAME",
            "SUBSTR", "SUBSTR1", "SUFFIXES", "SUM", "TAN", "TITLE", "TOARRAY", "TOATOM",
            "TOBOOLEAN", "TOKENS", "TONUMBER", "TOOBJECT", "TOSTRING", "TRIM", "TRUNC", "TYPE",
            "UNCOMPRESS", "UNNEST_POS", "UNNEST_POSITION", "UPPER", "URLDECODE", "URLENCODE",
            "UUID", "VARIANCE", "VARIANCE_POP", "VARIANCE_SAMP", "VAR_POP", "VAR_SAMP",
            "VECTOR_DECODE", "VECTOR_DISTANCE", "VECTOR_ENCODE", "VECTOR_NORMALISE",
            "VECTOR_NORMALIZE", "VERSION", "WEEKDAY_MILLIS", "WEEKDAY_STR");

    /**
     * Further spellings the query service answers to, and functions the reference documents
     * elsewhere ({@code CURL}, {@code ADVISOR}, time series).
     */
    private static final Set<String> OTHER = Set.of(
            "ADVISOR", "ARRAY_SWAP", "CURL", "IDIV", "INFER_VALUE", "ISBINARY", "IS_ARRAY",
            "IS_ATOM", "IS_BINARY", "IS_BOOLEAN", "IS_NUMBER", "IS_OBJECT", "IS_STRING",
            "IS_VECTOR", "JSON_DECODE", "JSON_ENCODE", "MB_LTRIM", "MB_RTRIM", "MB_TRIM",
            "MIN_VERSION", "NGRAMS", "POSITION0", "REGEXP_POSITION0", "REGEXP_POSITION1",
            "REGEX_MATCHES", "REGEX_POSITION0", "REGEX_POSITION1", "REGEX_SPLIT", "ROUND_EVEN",
            "SELF", "SUBSTR0", "TO_ARRAY", "TO_ATOM", "TO_BOOLEAN", "TO_NUMBER", "TO_OBJECT",
            "TO_STRING", "TYPENAME", "_TIMESERIES");

    /**
     * Reserved words: one in front of a parenthesis is syntax ({@code IN (…)},
     * {@code VALUES (…)}, {@code FILTER (WHERE …)}), since a function cannot be called by one
     * without back-quotes.
     */
    private static final Set<String> RESERVED = Set.of(
            "ADVISE", "ALL", "ALTER", "ANALYZE", "AND", "ANY", "ARRAY", "AS", "ASC", "AT", "BEGIN",
            "BETWEEN", "BINARY", "BOOLEAN", "BREAK", "BUCKET", "BUILD", "BY", "CACHE", "CALL",
            "CASE", "CAST", "CLUSTER", "COLLATE", "COLLECTION", "COMMIT", "COMMITTED", "CONNECT",
            "CONTINUE", "CORRELATED", "COVER", "CREATE", "CURRENT", "CYCLE", "DATABASE", "DATASET",
            "DATASTORE", "DECLARE", "DECREMENT", "DEFAULT", "DELETE", "DERIVED", "DESC",
            "DESCRIBE", "DISTINCT", "DO", "DROP", "EACH", "ELEMENT", "ELSE", "END", "ESCAPE",
            "EVERY", "EXCEPT", "EXCLUDE", "EXECUTE", "EXISTS", "EXPLAIN", "FALSE", "FETCH",
            "FILTER", "FIRST", "FLATTEN", "FLATTEN_KEYS", "FLUSH", "FOLLOWING", "FOR", "FORCE",
            "FROM", "FTS", "FUNCTION", "GOLANG", "GRANT", "GROUP", "GROUPS", "GSI", "HASH",
            "HAVING", "IF", "IGNORE", "ILIKE", "IN", "INCLUDE", "INCREMENT", "INDEX", "INFER",
            "INLINE", "INNER", "INSERT", "INTERSECT", "INTO", "IS", "ISOLATION", "JAVASCRIPT",
            "JOIN", "KEY", "KEYS", "KEYSPACE", "KNOWN", "LANGUAGE", "LAST", "LATERAL", "LEFT",
            "LET", "LETTING", "LEVEL", "LIKE", "LIMIT", "LSM", "MAP", "MAPPING", "MATCHED",
            "MATERIALIZED", "MAXVALUE", "MERGE", "MINUS", "MINVALUE", "MISSING", "NAMESPACE",
            "NAMESPACE_ID", "NEST", "NEXT", "NEXTVAL", "NL", "NO", "NOT", "NOT_A_TOKEN",
            "NTH_VALUE", "NULL", "NULLS", "NUMBER", "OBJECT", "OFFSET", "ON", "OPTION", "OPTIONS",
            "OR", "ORDER", "OTHERS", "OUTER", "OVER", "PARSE", "PARTITION", "PASSWORD", "PATH",
            "POOL", "PRECEDING", "PREPARE", "PREV", "PREVIOUS", "PREVVAL", "PRIMARY", "PRIVATE",
            "PRIVILEGE", "PROBE", "PROCEDURE", "PUBLIC", "RANGE", "RAW", "READ", "REALM",
            "RECURSIVE", "REDUCE", "RENAME", "REPLACE", "RESPECT", "RESTART", "RESTRICT", "RETURN",
            "RETURNING", "REVOKE", "RIGHT", "ROLE", "ROLES", "ROLLBACK", "ROW", "ROWS",
            "SATISFIES", "SAVEPOINT", "SCHEMA", "SCOPE", "SELECT", "SELF", "SEMI", "SEQUENCE",
            "SET", "SHOW", "SOME", "START", "STATISTICS", "STRING", "SYSTEM", "THEN", "TIES", "TO",
            "TRAN", "TRANSACTION", "TRIGGER", "TRUE", "TRUNCATE", "UNBOUNDED", "UNDER", "UNION",
            "UNIQUE", "UNKNOWN", "UNNEST", "UNSET", "UPDATE", "UPSERT", "USE", "USER", "USERS",
            "USING", "VALIDATE", "VALUE", "VALUED", "VALUES", "VECTOR", "VIA", "VIEW", "WHEN",
            "WHERE", "WHILE", "WINDOW", "WITH", "WITHIN", "WORK", "XOR", "_INDEX_CONDITION",
            "_INDEX_KEY");

    private static final Set<String> BUILT_IN = union(DOCUMENTED, OTHER);

    private CouchbaseFunctions() {
    }

    private static Set<String> union(Set<String> first, Set<String> second) {
        var all = new HashSet<>(first);
        all.addAll(second);
        return Set.copyOf(all);
    }

    /** Whether the language itself defines a function of this name, whatever its case. */
    static boolean builtIn(String name) {
        return BUILT_IN.contains(name.toUpperCase(Locale.ROOT));
    }

    /**
     * Whether the call whose name is the token at {@code nameAt} — the token in front of an
     * opening parenthesis — is to a user-defined function.
     */
    static boolean userDefined(List<Token> tokens, int nameAt) {
        var token = tokens.get(nameAt);
        if (token.kind() != Kind.WORD && token.kind() != Kind.QUOTED_IDENT) {
            return false;
        }
        if (nameAt > 0 && tokens.get(nameAt - 1).isSymbol(".")) {
            return true;
        }
        if (builtIn(token.value())) {
            return false;
        }
        return token.kind() == Kind.QUOTED_IDENT || !RESERVED.contains(token.value());
    }

    /**
     * Whether a statement that reads or changes documents calls a user-defined function anywhere.
     * A DDL statement and {@code UPDATE STATISTICS} name keyspaces and index keys in front of a
     * parenthesis, and run no function over another keyspace; they are never reported.
     */
    static boolean callsUserDefined(CouchbaseStatementKind kind, List<Token> tokens) {
        if (kind == CouchbaseStatementKind.DDL || updatesStatistics(kind, tokens)) {
            return false;
        }
        for (int i = 0; i + 1 < tokens.size(); i++) {
            if (tokens.get(i + 1).isSymbol("(") && !opensColumnList(tokens, i + 2)
                    && userDefined(tokens, i)) {
                return true;
            }
        }
        return false;
    }

    private static boolean updatesStatistics(CouchbaseStatementKind kind, List<Token> tokens) {
        if (kind != CouchbaseStatementKind.UPDATE) {
            return false;
        }
        for (int i = 0; i + 1 < tokens.size(); i++) {
            if (tokens.get(i).isWord("UPDATE") && tokens.get(i).depth() == 0) {
                return tokens.get(i + 1).isWord("STATISTICS");
            }
        }
        return false;
    }

    /** {@code INSERT INTO ks [alias] (KEY, VALUE)}: the keyspace or its alias is no function. */
    private static boolean opensColumnList(List<Token> tokens, int i) {
        return i < tokens.size()
                && (tokens.get(i).isWord("KEY") || tokens.get(i).isWord("PRIMARY"));
    }
}
