package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.DbType;

/**
 * Fails closed when AccessFlow's JSqlParser view of a statement could differ from the target
 * server's own lexer, so that the table the allow-list authorises is always the table the server
 * runs.
 *
 * <p>The proxy parses every relational statement with JSqlParser, extracts the referenced tables
 * from that parse, checks them against the grant, and then executes the <em>submitted text</em>.
 * That is only sound while JSqlParser and the server agree on where comments and string literals
 * begin and end. They do not always agree — MySQL and MariaDB execute the body of a
 * {@code /*! … *}{@code /} comment, treat {@code --} as a comment only when whitespace follows,
 * read {@code #} to end of line, escape {@code \} inside strings, and read {@code "…"} as a string;
 * PostgreSQL escapes {@code \} inside an {@code E'…'} string, and inside every string on a session
 * with {@code standard_conforming_strings} off; Oracle does not nest block comments; JSqlParser
 * reads {@code //} as a line comment and {@code q'[…]'} as one literal on every dialect, where a
 * server divides and (Oracle aside) sees an identifier and a string; and several servers split
 * tokens on Unicode separators JSqlParser folds into an identifier. Each disagreement lets a reader
 * name one table to the gate and read another from the server.
 *
 * <p>Rather than re-implement every server's lexer, this guard refuses any statement that contains
 * a construct whose interpretation is not provably identical across the two. It is deliberately a
 * forward scan with no SQL grammar of its own: it only distinguishes code from comments and string
 * / identifier literals, using the target dialect's own quoting and escaping rules so it never
 * fires inside a legitimate literal. When it cannot be certain the two lexers agree, it rejects.
 *
 * <p>The cost is a small, documented set of false positives (rejected rather than mis-authorised):
 * a MySQL / MariaDB single-quoted string containing a backslash or a double-quoted string, a
 * PostgreSQL {@code E'…'} string containing a backslash or a plain string with a quote right after
 * an odd run of backslashes, a {@code q'…'} literal, and a {@code //} operator. Each can be
 * rewritten with a bound parameter, doubled quotes or a space. Documented in
 * {@code docs/07-security.md}.
 */
final class DialectSqlLexGuard {

    /** The i18n key the parser and executor throw with when {@link #reject} fires. */
    static final String REASON_KEY = "error.sql_lexical_ambiguous";

    private DialectSqlLexGuard() {
    }

    /** Whether this guard governs {@code dbType} (the in-process relational JDBC engines). */
    static boolean applies(DbType dbType) {
        return dbType == DbType.POSTGRESQL || dbType == DbType.MYSQL || dbType == DbType.MARIADB
                || dbType == DbType.ORACLE || dbType == DbType.MSSQL || dbType == DbType.CUSTOM;
    }

    /**
     * Whether {@code sql} must be refused on {@code dbType} because AccessFlow's parse of it could
     * disagree with the server. {@code true} means reject with HTTP 422; {@code false} means the
     * text is lexically unambiguous and the ordinary parse may proceed. Never throws.
     */
    static boolean reject(String sql, DbType dbType) {
        if (sql == null || dbType == null || !applies(dbType)) {
            return false;
        }
        // CUSTOM may speak the MySQL wire protocol (the connector catalog allows it), so it is held
        // to the strictest, MySQL-family rules.
        boolean mysqlFamily = dbType == DbType.MYSQL || dbType == DbType.MARIADB
                || dbType == DbType.CUSTOM;
        boolean nestsBlockComments = dbType == DbType.POSTGRESQL || dbType == DbType.MSSQL;
        boolean postgres = dbType == DbType.POSTGRESQL;
        int n = sql.length();
        int i = 0;
        while (i < n) {
            char c = sql.charAt(i);
            if (isForbiddenInCode(c)) {
                return true;
            }
            // -- line comment
            if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                if (mysqlFamily) {
                    char after = i + 2 < n ? sql.charAt(i + 2) : '\0';
                    boolean serverTreatsAsComment = i + 2 >= n
                            || Character.isWhitespace(after) || Character.isISOControl(after);
                    if (!serverTreatsAsComment) {
                        return true; // '--x' is not a comment on MySQL / MariaDB, but it is to JSqlParser
                    }
                }
                int end = endOfLineComment(sql, i + 2);
                if (end < 0) {
                    return true; // a lone CR the server reads past but JSqlParser stops at
                }
                i = end;
                continue;
            }
            // # line comment (MySQL / MariaDB only); JSqlParser does not treat it as one
            if (c == '#') {
                if (mysqlFamily) {
                    return true;
                }
                i++;
                continue;
            }
            // '//' is a line comment to JSqlParser and a division sign (then whatever follows, a
            // block comment included) to every server
            if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '/') {
                return true;
            }
            // /* block comment, /*! executable comment, nested comments
            if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                if (mysqlFamily && isExecutableComment(sql, i)) {
                    return true; // /*! … */ and /*M! … */ run on the server
                }
                int end = endOfBlockComment(sql, i, nestsBlockComments);
                if (end < 0) {
                    return true; // a nested /* the server would not nest
                }
                i = end;
                continue;
            }
            // $$ dollar-quoted string token: a string to JSqlParser, not to a MySQL server
            if (mysqlFamily && c == '$' && i + 1 < n && sql.charAt(i + 1) == '$') {
                return true;
            }
            // PostgreSQL dollar-quoted string ($tag$ … $tag$) — a real literal; scan past it
            if (postgres && c == '$') {
                int end = endOfDollarString(sql, i);
                if (end > i) {
                    i = end;
                    continue;
                }
            }
            // ' single-quoted string
            if (c == '\'') {
                boolean escapes = mysqlFamily || (postgres && isEscapeStringPrefix(sql, i));
                int end = endOfSingleQuote(sql, i, escapes, postgres);
                if (end < 0) {
                    return true; // a backslash whose escaping the two lexers read differently
                }
                i = end;
                continue;
            }
            // " double-quoted: a string on MySQL, a quoted identifier elsewhere
            if (c == '"') {
                if (mysqlFamily) {
                    return true;
                }
                i = endOfQuoted(sql, i, '"');
                continue;
            }
            // ` backtick-quoted identifier
            if (c == '`') {
                i = endOfQuoted(sql, i, '`');
                continue;
            }
            // [ … ] bracket-quoted identifier (SQL Server). JSqlParser, as AccessFlow configures it,
            // has no square-bracket quoting: it lexes the body as code, so a quote or a comment
            // opener in there starts a literal or a comment the server never sees.
            if (dbType == DbType.MSSQL && c == '[') {
                int end = endOfBracketQuoted(sql, i);
                if (bracketBodyMisleadsParser(sql, i + 1, end)) {
                    return true;
                }
                i = end;
                continue;
            }
            // q'…' / nq'…' alternate quoting. JSqlParser reads it as one literal on every dialect:
            // against Oracle its match is greedy and disagrees, and every other server reads an
            // identifier followed by an ordinary string that ends at the next quote.
            if (isAlternateQuoteStart(sql, i)) {
                return true;
            }
            i++;
        }
        return false;
    }

    /**
     * ASCII control characters other than tab / newline / carriage return, and non-ASCII space or
     * format characters, are rejected in code position: JSqlParser folds many of them into an
     * identifier while a server splits tokens on them (a Unicode zero-width space between
     * {@code FROM} and a table name, say), or rejects them where a server treats them as blanks.
     * They have no legitimate place outside a string literal.
     */
    private static boolean isForbiddenInCode(char c) {
        if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
            return false;
        }
        if (c < 0x20 || c == 0x7f) {
            return true;
        }
        if (c < 0x7f) {
            return false;
        }
        int type = Character.getType(c);
        return c == '\u0085'
                || type == Character.FORMAT
                || type == Character.SPACE_SEPARATOR
                || type == Character.LINE_SEPARATOR
                || type == Character.PARAGRAPH_SEPARATOR;
    }

    /** {@code true} when the block comment opening at {@code open} is {@code /*!} or {@code /*M!}. */
    private static boolean isExecutableComment(String sql, int open) {
        int i = open + 2;
        int n = sql.length();
        if (i < n && (sql.charAt(i) == 'M' || sql.charAt(i) == 'm')) {
            i++;
        }
        return i < n && sql.charAt(i) == '!';
    }

    /**
     * The index just past a {@code --} / {@code #} line comment that began at {@code from}, or
     * {@code -1} when it holds a lone CR: JSqlParser ends the comment at the CR, the server runs on
     * to the LF, so the text between would be comment to one and code to the other.
     */
    private static int endOfLineComment(String sql, int from) {
        int n = sql.length();
        int i = from;
        while (i < n && sql.charAt(i) != '\n') {
            if (sql.charAt(i) == '\r' && !(i + 1 < n && sql.charAt(i + 1) == '\n')) {
                return -1;
            }
            i++;
        }
        return i; // index of the '\n', or n at end of input
    }

    /**
     * The index just past the block comment opening at {@code open}, or {@code -1} when a server
     * that does not nest comments would close it earlier than JSqlParser (which nests): an inner
     * {@code /*} is then a divergence. An unterminated comment runs to the end on both and is not a
     * divergence.
     */
    private static int endOfBlockComment(String sql, int open, boolean nests) {
        int n = sql.length();
        int depth = 1;
        int i = open + 2;
        while (i < n) {
            if (sql.charAt(i) == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                if (!nests) {
                    return -1;
                }
                depth++;
                i += 2;
                continue;
            }
            if (sql.charAt(i) == '*' && i + 1 < n && sql.charAt(i + 1) == '/') {
                depth--;
                i += 2;
                if (depth == 0) {
                    return i;
                }
                continue;
            }
            i++;
        }
        return n; // unterminated
    }

    /**
     * The index just past a single-quoted string opening at {@code open}, or {@code -1} when
     * {@code escapes} and the body holds a backslash: with backslash escaping the server's string
     * ends somewhere JSqlParser's (in the configuration AccessFlow uses) does not.
     *
     * <p>{@code mayEscape} is a server that escapes with a backslash only on some sessions
     * (PostgreSQL with {@code standard_conforming_strings} off, which a session can switch for
     * itself). The two readings of a string part only at a quote that follows an odd run of
     * backslashes — escaped under one, a quote under the other — so that alone answers {@code -1}.
     */
    private static int endOfSingleQuote(String sql, int open, boolean escapes, boolean mayEscape) {
        int n = sql.length();
        int i = open + 1;
        int backslashRun = 0;
        while (i < n) {
            char c = sql.charAt(i);
            if (c == '\\') {
                if (escapes) {
                    return -1;
                }
                backslashRun++;
                i++;
                continue;
            }
            if (c == '\'') {
                if (mayEscape && backslashRun % 2 == 1) {
                    return -1;
                }
                backslashRun = 0;
                if (i + 1 < n && sql.charAt(i + 1) == '\'') {
                    i += 2; // doubled quote stays inside the string
                    continue;
                }
                return i + 1;
            }
            backslashRun = 0;
            i++;
        }
        return n; // unterminated; JSqlParser will reject it
    }

    /** The index just past a {@code quote}-delimited identifier (doubled delimiter escapes it). */
    private static int endOfQuoted(String sql, int open, char quote) {
        int n = sql.length();
        int i = open + 1;
        while (i < n) {
            if (sql.charAt(i) == quote) {
                if (i + 1 < n && sql.charAt(i + 1) == quote) {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return n;
    }

    /** The index just past a {@code [ … ]} identifier (SQL Server; {@code ]]} escapes {@code ]}). */
    private static int endOfBracketQuoted(String sql, int open) {
        int n = sql.length();
        int i = open + 1;
        while (i < n) {
            if (sql.charAt(i) == ']') {
                if (i + 1 < n && sql.charAt(i + 1) == ']') {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return n;
    }

    /**
     * Whether the body {@code sql[from, to)} of a {@code [ … ]} identifier holds a character
     * sequence JSqlParser would read as the start of a string, a quoted identifier or a comment.
     */
    private static boolean bracketBodyMisleadsParser(String sql, int from, int to) {
        int end = Math.min(to, sql.length());
        for (int i = from; i < end; i++) {
            char c = sql.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                return true;
            }
            if (i + 1 < end) {
                char next = sql.charAt(i + 1);
                if ((c == '-' && next == '-') || (c == '/' && next == '*')
                        || (c == '*' && next == '/') || (c == '/' && next == '/')) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The index just past a PostgreSQL dollar-quoted string ({@code $tag$ … $tag$}) opening at
     * {@code open}, or {@code open} itself when this {@code $} does not open one (a positional
     * parameter {@code $1}, say).
     */
    private static int endOfDollarString(String sql, int open) {
        int n = sql.length();
        int i = open + 1;
        while (i < n && (isAsciiLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_')) {
            i++;
        }
        if (i >= n || sql.charAt(i) != '$') {
            return open; // not a dollar-quote delimiter
        }
        String tag = sql.substring(open, i + 1); // includes both $
        int close = sql.indexOf(tag, i + 1);
        return close < 0 ? n : close + tag.length();
    }

    /** Whether the {@code '} at {@code quote} is an {@code E'} / {@code e'} escape-string literal. */
    private static boolean isEscapeStringPrefix(String sql, int quote) {
        if (quote == 0) {
            return false;
        }
        char prev = sql.charAt(quote - 1);
        if (prev != 'e' && prev != 'E') {
            return false;
        }
        return quote - 2 < 0 || !isIdentifierPart(sql.charAt(quote - 2));
    }

    /** Whether {@code q'} / {@code Q'} / {@code nq'} / {@code Nq'} opens at {@code i}. */
    private static boolean isAlternateQuoteStart(String sql, int i) {
        int n = sql.length();
        char c = sql.charAt(i);
        if ((c == 'q' || c == 'Q') && i + 1 < n && sql.charAt(i + 1) == '\'') {
            return i == 0 || !isIdentifierPart(sql.charAt(i - 1));
        }
        if ((c == 'n' || c == 'N') && i + 2 < n
                && (sql.charAt(i + 1) == 'q' || sql.charAt(i + 1) == 'Q')
                && sql.charAt(i + 2) == '\'') {
            return i == 0 || !isIdentifierPart(sql.charAt(i - 1));
        }
        return false;
    }

    private static boolean isIdentifierPart(char c) {
        return isAsciiLetterOrDigit(c) || c == '_' || c == '$' || c == '#';
    }

    private static boolean isAsciiLetterOrDigit(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }
}
