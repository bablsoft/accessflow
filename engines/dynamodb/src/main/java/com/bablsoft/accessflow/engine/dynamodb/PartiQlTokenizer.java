package com.bablsoft.accessflow.engine.dynamodb;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Single-pass lexer for DynamoDB PartiQL. Produces a flat token stream with enough structure for the
 * classifier ({@link PartiQlQueryParser}) and the WHERE-splice rewriter
 * ({@link DynamoDbRowSecurityApplier}): each token carries its source offsets and the
 * paren/bracket/brace nesting depth at which it appears (so the {@code {…}} map and {@code […]} list
 * literals of an {@code INSERT … VALUE} are tracked, and the {@code ?} placeholder is a single
 * symbol). Comments ({@code --}, {@code /* … *}{@code /}) are skipped; single-quoted strings (with
 * {@code ''} doubling) and double-quoted identifiers (with {@code ""} doubling) are single tokens,
 * so keywords inside them can never be mistaken for clause boundaries. Unterminated
 * literals/comments or unbalanced brackets raise {@link PartiQlParseException}
 * ({@code error.dynamodb.unbalanced}).
 *
 * <p>The rewriter splices into the submitted text, so the lexer has to split it exactly where the
 * server does. Where the two could part ways the text is refused ({@code
 * error.sql_lexical_ambiguous}) rather than guessed at: a carriage return that is not part of a
 * CRLF (the server ends a {@code --} comment there), {@code //} outside a literal or comment (no
 * comment to the server), and digits running into letters (the server reads {@code 5WHERE} as two
 * tokens).
 */
final class PartiQlTokenizer {

    enum Kind { WORD, QUOTED_IDENT, STRING, NUMBER, SYMBOL }

    /**
     * @param kind  lexical class of the token
     * @param text  raw source slice (quotes included for QUOTED_IDENT/STRING)
     * @param value normalized value — unquoted identifier text for QUOTED_IDENT, uppercase keyword
     *              for WORD, raw text otherwise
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

        /** The case-preserved table/attribute identifier (DynamoDB names are case-sensitive). */
        String identifier() {
            return kind == Kind.QUOTED_IDENT ? value : text;
        }
    }

    static final String AMBIGUOUS = "error.sql_lexical_ambiguous";

    private static final Pattern NUMBER = Pattern.compile("[0-9]+(\\.[0-9]*)?([eE][+-]?[0-9]+)?");
    /** A number up to the {@code e} of an exponent whose sign is still to come. */
    private static final Pattern MANTISSA = Pattern.compile("[0-9]+(\\.[0-9]*)?[eE]");

    private PartiQlTokenizer() {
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
            if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '/') {
                // Not a comment to DynamoDB: what follows would be live text there.
                throw new PartiQlParseException(AMBIGUOUS);
            }
            if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                i = blockCommentEnd(sql, i);
                continue;
            }
            if (c == '\'') {
                int end = quotedEnd(sql, i, '\'');
                tokens.add(new Token(Kind.STRING, sql.substring(i, end), sql.substring(i, end),
                        depth, i, end));
                i = end;
                continue;
            }
            if (c == '"') {
                int end = quotedEnd(sql, i, '"');
                var inner = sql.substring(i + 1, end - 1).replace("\"\"", "\"");
                tokens.add(new Token(Kind.QUOTED_IDENT, sql.substring(i, end), inner, depth, i, end));
                i = end;
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int end = i + 1;
                while (end < n && (Character.isLetterOrDigit(sql.charAt(end)) || sql.charAt(end) == '_')) {
                    end++;
                }
                var word = sql.substring(i, end);
                tokens.add(new Token(Kind.WORD, word, word.toUpperCase(Locale.ROOT), depth, i, end));
                i = end;
                continue;
            }
            if (Character.isDigit(c)) {
                int end = numberEnd(sql, i);
                var num = sql.substring(i, end);
                tokens.add(new Token(Kind.NUMBER, num, num, depth, i, end));
                i = end;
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
                    throw new PartiQlParseException("error.dynamodb.unbalanced");
                }
                tokens.add(new Token(Kind.SYMBOL, String.valueOf(c), String.valueOf(c), depth, i, i + 1));
                i++;
                continue;
            }
            tokens.add(new Token(Kind.SYMBOL, String.valueOf(c), String.valueOf(c), depth, i, i + 1));
            i++;
        }
        if (depth != 0) {
            throw new PartiQlParseException("error.dynamodb.unbalanced");
        }
        return tokens;
    }

    /** The server ends a line comment at a lone CR; this lexer, like most, only at LF. */
    private static void rejectLoneCarriageReturn(String sql) {
        for (int i = sql.indexOf('\r'); i >= 0; i = sql.indexOf('\r', i + 1)) {
            if (i + 1 >= sql.length() || sql.charAt(i + 1) != '\n') {
                throw new PartiQlParseException(AMBIGUOUS);
            }
        }
    }

    /**
     * End of a numeric literal. Digits that run into letters are refused, because the server
     * splits them ({@code 5WHERE} is {@code 5} then {@code WHERE}) and this lexer would not.
     */
    private static int numberEnd(String sql, int from) {
        int n = sql.length();
        int end = from + 1;
        while (end < n && (Character.isLetterOrDigit(sql.charAt(end)) || sql.charAt(end) == '.')) {
            end++;
        }
        boolean signedExponent = MANTISSA.matcher(sql).region(from, end).matches() && end + 1 < n
                && (sql.charAt(end) == '+' || sql.charAt(end) == '-')
                && Character.isDigit(sql.charAt(end + 1));
        if (signedExponent) {
            end++;
            while (end < n && (Character.isLetterOrDigit(sql.charAt(end)) || sql.charAt(end) == '.')) {
                end++;
            }
        }
        boolean runsOn = end < n && sql.charAt(end) == '_';
        if (runsOn || !NUMBER.matcher(sql).region(from, end).matches()) {
            throw new PartiQlParseException(AMBIGUOUS);
        }
        return end;
    }

    private static int lineCommentEnd(String sql, int from) {
        int end = sql.indexOf('\n', from);
        return end < 0 ? sql.length() : end + 1;
    }

    private static int blockCommentEnd(String sql, int from) {
        int end = sql.indexOf("*/", from + 2);
        if (end < 0) {
            throw new PartiQlParseException("error.dynamodb.unbalanced");
        }
        return end + 2;
    }

    /** End offset (exclusive) of a quoted run starting at {@code from}; handles {@code ''}/{@code ""} doubling. */
    private static int quotedEnd(String sql, int from, char quote) {
        int i = from + 1;
        int n = sql.length();
        while (i < n) {
            char c = sql.charAt(i);
            if (c == quote) {
                if (i + 1 < n && sql.charAt(i + 1) == quote) {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        throw new PartiQlParseException("error.dynamodb.unbalanced");
    }
}
