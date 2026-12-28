package com.bablsoft.accessflow.engine.databricks;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Single-pass lexer for Databricks SQL (the Spark SQL family). Produces a flat token stream with
 * enough structure for the classifier ({@link DatabricksQueryParser}) and the WHERE-splice
 * rewriter ({@link DatabricksRowSecurityApplier}): each token carries its source offsets and the
 * paren/bracket/brace nesting depth at which it appears. Comments ({@code --} line and
 * {@code /* … *}{@code /} block), single- and double-quoted strings (both with backslash escapes
 * and quote doubling), {@code r'…'} raw strings (no escapes at all), and backtick-quoted
 * identifiers (with {@code ``} doubling) are single tokens, so keywords inside them can never be
 * mistaken for clause boundaries. Where Spark's lexer would read the text differently — a lone
 * CR, a line comment ending in a backslash, a block comment that opens another one — the
 * statement is refused ({@code error.databricks.unsupported_statement}). A {@code :name}
 * named-parameter marker is lexed as one {@link Kind#NAMED_PARAM} token (the classifier rejects
 * it), while the {@code ::} cast shorthand is a single {@code ::} symbol and a bare {@code :} is a
 * plain symbol — neither counts as a parameter marker. Nor does the {@code :} of a field read
 * out of a JSON or {@code VARIANT} value ({@code raw:store.owner}): it is written straight after
 * the value it reads, where a marker cannot stand, and is lexed as the symbol followed by the
 * field's name as an identifier, never as a keyword. Unterminated literals/comments or
 * unbalanced brackets raise {@link DatabricksParseException} ({@code error.databricks.unbalanced}).
 */
final class DatabricksSqlTokenizer {

    enum Kind { WORD, BACKTICK_IDENT, STRING, NUMBER, SYMBOL, NAMED_PARAM }

    /**
     * @param kind  lexical class of the token
     * @param text  raw source slice (quotes/backticks included for STRING/BACKTICK_IDENT)
     * @param value normalized value — unquoted identifier text for BACKTICK_IDENT, uppercase
     *              keyword for WORD, raw text otherwise
     * @param depth paren/bracket/brace nesting depth at the token's start (0 = top level)
     * @param start inclusive start offset in the original statement text
     * @param end   exclusive end offset in the original statement text
     */
    record Token(Kind kind, String text, String value, int depth, int start, int end) {

        boolean isWord(String upper) {
            return kind == Kind.WORD && value.equals(upper);
        }

        boolean isSymbol(String symbol) {
            return kind == Kind.SYMBOL && text.equals(symbol);
        }

        /** The raw identifier text (backticks stripped for a quoted identifier). */
        String identifier() {
            return kind == Kind.BACKTICK_IDENT ? value : text;
        }
    }

    /**
     * Words an expression can follow. A colon written straight after one of them starts a
     * parameter marker ({@code THEN:p}), not a field read. The list need not be complete: a marker
     * that is taken for a field reaches the warehouse as the marker it is, where it has no value
     * bound and the statement fails, and the engine's own marker prefix is refused separately.
     */
    private static final Set<String> NOT_A_VALUE = Set.of(
            "SELECT", "DISTINCT", "ALL", "FROM", "WHERE", "AND", "OR", "NOT", "CASE", "WHEN", "THEN",
            "ELSE", "IN", "LIKE", "ILIKE", "RLIKE", "REGEXP", "BETWEEN", "IS", "ON", "BY", "HAVING",
            "QUALIFY", "LIMIT", "OFFSET", "VALUES", "SET", "AS", "USING", "WITH", "OVER", "FILTER",
            "DIV", "ESCAPE", "ANY", "SOME", "EXISTS", "INTERVAL", "RETURN", "UNION", "EXCEPT",
            "INTERSECT", "MINUS", "JOIN", "LATERAL");

    private DatabricksSqlTokenizer() {
    }

    /**
     * Whether the colon at {@code at} follows a value with nothing between them: a name, a quoted
     * name, or a closing bracket.
     */
    private static boolean endsValue(List<Token> tokens, int at) {
        if (tokens.isEmpty()) {
            return false;
        }
        var previous = tokens.get(tokens.size() - 1);
        if (previous.end() != at) {
            return false;
        }
        return switch (previous.kind()) {
            case BACKTICK_IDENT -> true;
            case WORD -> !NOT_A_VALUE.contains(previous.value());
            case SYMBOL -> previous.text().equals(")") || previous.text().equals("]");
            default -> false;
        };
    }

    /** Tokenize a full submission (possibly several {@code ;}-separated statements). */
    static List<Token> tokenize(String sql) {
        rejectLoneCarriageReturn(sql);
        var tokens = new ArrayList<Token>();
        int depth = 0;
        int i = 0;
        int n = sql.length();
        while (i < n) {
            char c = sql.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                i = lineCommentEnd(sql, i);
                continue;
            }
            if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                i = blockCommentEnd(sql, i);
                continue;
            }
            if (c == '\'' || c == '"') {
                int end = stringEnd(sql, i, c);
                tokens.add(new Token(Kind.STRING, sql.substring(i, end), sql.substring(i, end),
                        depth, i, end));
                i = end;
                continue;
            }
            if (c == '`') {
                int end = backtickEnd(sql, i);
                var inner = sql.substring(i + 1, end - 1).replace("``", "`");
                tokens.add(new Token(Kind.BACKTICK_IDENT, sql.substring(i, end), inner, depth, i, end));
                i = end;
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int end = i + 1;
                while (end < n && (Character.isLetterOrDigit(sql.charAt(end)) || sql.charAt(end) == '_')) {
                    end++;
                }
                var word = sql.substring(i, end);
                if (word.equalsIgnoreCase("r") && end < n
                        && (sql.charAt(end) == '\'' || sql.charAt(end) == '"')) {
                    // Raw string literal (r'…' / R"…"): nothing inside escapes anything.
                    int close = sql.indexOf(sql.charAt(end), end + 1);
                    if (close < 0) {
                        throw new DatabricksParseException("error.databricks.unbalanced");
                    }
                    tokens.add(new Token(Kind.STRING, sql.substring(i, close + 1),
                            sql.substring(i, close + 1), depth, i, close + 1));
                    i = close + 1;
                    continue;
                }
                tokens.add(new Token(Kind.WORD, word, word.toUpperCase(Locale.ROOT), depth, i, end));
                i = end;
                continue;
            }
            if (Character.isDigit(c)) {
                int end = i + 1;
                while (end < n && (Character.isLetterOrDigit(sql.charAt(end)) || sql.charAt(end) == '.')) {
                    end++;
                }
                var num = sql.substring(i, end);
                tokens.add(new Token(Kind.NUMBER, num, num, depth, i, end));
                i = end;
                continue;
            }
            if (c == ':') {
                // '::' is the cast shorthand (a single symbol, never a parameter marker); a ':'
                // directly followed by an identifier start is a named-parameter marker.
                if (i + 1 < n && sql.charAt(i + 1) == ':') {
                    tokens.add(new Token(Kind.SYMBOL, "::", "::", depth, i, i + 2));
                    i += 2;
                    continue;
                }
                if (i + 1 < n && (Character.isLetter(sql.charAt(i + 1)) || sql.charAt(i + 1) == '_')) {
                    int end = i + 2;
                    while (end < n && (Character.isLetterOrDigit(sql.charAt(end))
                            || sql.charAt(end) == '_')) {
                        end++;
                    }
                    boolean rawString = end == i + 2 && Character.toLowerCase(sql.charAt(i + 1)) == 'r'
                            && end < n && (sql.charAt(end) == '\'' || sql.charAt(end) == '"');
                    // value:r'…' would be read here as a field r and an ordinary string, and by
                    // Spark as a raw one, which ends elsewhere: left a marker, it is refused.
                    if (!rawString && endsValue(tokens, i)) {
                        // value:field — the name is a field of the value, whatever word it is.
                        var name = sql.substring(i + 1, end);
                        tokens.add(new Token(Kind.SYMBOL, ":", ":", depth, i, i + 1));
                        tokens.add(new Token(Kind.BACKTICK_IDENT, name, name, depth, i + 1, end));
                        i = end;
                        continue;
                    }
                    var text = sql.substring(i, end);
                    tokens.add(new Token(Kind.NAMED_PARAM, text, text, depth, i, end));
                    i = end;
                    continue;
                }
                tokens.add(new Token(Kind.SYMBOL, ":", ":", depth, i, i + 1));
                i++;
                continue;
            }
            if (c == '(' || c == '[' || c == '{') {
                tokens.add(new Token(Kind.SYMBOL, String.valueOf(c), String.valueOf(c), depth, i, i + 1));
                depth++;
                i++;
                continue;
            }
            if (c == ')' || c == ']' || c == '}') {
                depth--;
                if (depth < 0) {
                    throw new DatabricksParseException("error.databricks.unbalanced");
                }
                tokens.add(new Token(Kind.SYMBOL, String.valueOf(c), String.valueOf(c), depth, i, i + 1));
                i++;
                continue;
            }
            tokens.add(new Token(Kind.SYMBOL, String.valueOf(c), String.valueOf(c), depth, i, i + 1));
            i++;
        }
        if (depth != 0) {
            throw new DatabricksParseException("error.databricks.unbalanced");
        }
        return tokens;
    }

    /**
     * A CR that is not part of a CRLF. Spark ends a line comment at it, this lexer only at LF, so
     * text after it would be live for the server and commented out here.
     */
    private static void rejectLoneCarriageReturn(String sql) {
        for (int i = sql.indexOf('\r'); i >= 0; i = sql.indexOf('\r', i + 1)) {
            if (i + 1 >= sql.length() || sql.charAt(i + 1) != '\n') {
                throw new DatabricksParseException("error.databricks.unsupported_statement", "\\r");
            }
        }
    }

    /**
     * End offset (exclusive) of the line comment starting at {@code from}. Spark carries a line
     * comment on past a backslash-newline, so the next line would be commented out for the server
     * and live here: refused.
     */
    private static int lineCommentEnd(String sql, int from) {
        int end = sql.indexOf('\n', from);
        if (end > from && sql.charAt(end - 1) == '\\') {
            throw new DatabricksParseException("error.databricks.unsupported_statement", "--");
        }
        return end < 0 ? sql.length() : end + 1;
    }

    /**
     * End offset (exclusive) of the block comment starting at {@code from}. Spark nests block
     * comments, so one that opens another inside ends somewhere else for the server: refused.
     */
    private static int blockCommentEnd(String sql, int from) {
        int end = sql.indexOf("*/", from + 2);
        if (end < 0) {
            throw new DatabricksParseException("error.databricks.unbalanced");
        }
        int nested = sql.indexOf("/*", from + 2);
        if (nested >= 0 && nested < end) {
            throw new DatabricksParseException("error.databricks.unsupported_statement", "/*");
        }
        return end + 2;
    }

    /**
     * End offset (exclusive) of a string literal starting at {@code from}. Handles both quote
     * doubling ({@code ''} / {@code ""}) and backslash escapes ({@code \'} / {@code \"} — Spark
     * SQL strings are backslash-escaped by default).
     */
    private static int stringEnd(String sql, int from, char quote) {
        int i = from + 1;
        int n = sql.length();
        while (i < n) {
            char c = sql.charAt(i);
            if (c == '\\' && i + 1 < n) {
                i += 2;
                continue;
            }
            if (c == quote) {
                if (i + 1 < n && sql.charAt(i + 1) == quote) {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        throw new DatabricksParseException("error.databricks.unbalanced");
    }

    /** End offset (exclusive) of a backtick-quoted identifier; handles {@code ``} doubling. */
    private static int backtickEnd(String sql, int from) {
        int i = from + 1;
        int n = sql.length();
        while (i < n) {
            char c = sql.charAt(i);
            if (c == '`') {
                if (i + 1 < n && sql.charAt(i + 1) == '`') {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        throw new DatabricksParseException("error.databricks.unbalanced");
    }
}
