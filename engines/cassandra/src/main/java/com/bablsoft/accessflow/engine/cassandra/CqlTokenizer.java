package com.bablsoft.accessflow.engine.cassandra;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Single-pass lexer for CQL. Produces a flat token stream with enough structure for the classifier
 * ({@link CqlQueryParser}) and the WHERE-splice rewriter ({@link CassandraRowSecurityApplier}):
 * each token carries its source offsets and the paren/bracket/brace nesting depth at which it
 * appears. Comments ({@code --}, {@code //} and {@code /* … *}{@code /}) are skipped; string
 * literals ({@code '…'} with {@code ''} doubling, and {@code $$…$$}) and double-quoted identifiers
 * ({@code "…"}, with {@code ""} doubling) are single tokens, so keywords inside them can never be
 * mistaken for clause boundaries. Unterminated literals/comments or unbalanced brackets raise
 * {@link CqlParseException} ({@code error.cassandra.unbalanced}).
 *
 * <p>The rewriter splices into the submitted text, so the lexer has to split it exactly where the
 * server does. Where the two could part ways the text is refused ({@code
 * error.sql_lexical_ambiguous}) rather than guessed at: a carriage return that is not part of a
 * CRLF (the server ends a line comment there), a line comment that reaches the end of the input
 * (a server syntax error), and digits running into letters in anything but a number, hex, duration
 * or uuid literal (the server reads {@code 5LIMIT} as two tokens).
 */
final class CqlTokenizer {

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

        /** The CQL internal-form identifier: lowercased for WORD, case-preserved for QUOTED_IDENT. */
        String identifier() {
            return kind == Kind.QUOTED_IDENT ? value : value.toLowerCase(Locale.ROOT);
        }
    }

    static final String AMBIGUOUS = "error.sql_lexical_ambiguous";

    private static final Pattern NUMBER = Pattern.compile("[0-9]+(\\.[0-9]*)?([eE][+-]?[0-9]+)?");
    /** A number up to the {@code e} of an exponent whose sign is still to come. */
    private static final Pattern MANTISSA = Pattern.compile("[0-9]+(\\.[0-9]*)?[eE]");
    private static final Pattern HEX = Pattern.compile("0[xX][0-9a-fA-F]*");
    private static final Pattern DURATION = Pattern.compile(
            "([0-9]+(y|mo|w|d|h|m|s|ms|us|ns))+", Pattern.CASE_INSENSITIVE);
    private static final Pattern UUID = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final int UUID_LENGTH = 36;

    private CqlTokenizer() {
    }

    /** Tokenize a full submission (possibly several {@code ;}-separated statements). */
    static List<Token> tokenize(String cql) {
        rejectLoneCarriageReturn(cql);
        var tokens = new ArrayList<Token>();
        int depth = 0;
        int i = 0;
        int n = cql.length();
        while (i < n) {
            char c = cql.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if ((c == '-' && i + 1 < n && cql.charAt(i + 1) == '-')
                    || (c == '/' && i + 1 < n && cql.charAt(i + 1) == '/')) {
                i = lineCommentEnd(cql, i);
                continue;
            }
            if (c == '/' && i + 1 < n && cql.charAt(i + 1) == '*') {
                i = blockCommentEnd(cql, i);
                continue;
            }
            if (c == '\'') {
                int end = quotedEnd(cql, i, '\'');
                tokens.add(new Token(Kind.STRING, cql.substring(i, end), cql.substring(i, end),
                        depth, i, end));
                i = end;
                continue;
            }
            if (c == '$' && i + 1 < n && cql.charAt(i + 1) == '$') {
                int end = dollarQuotedEnd(cql, i);
                tokens.add(new Token(Kind.STRING, cql.substring(i, end), cql.substring(i, end),
                        depth, i, end));
                i = end;
                continue;
            }
            if (c == '"') {
                int end = quotedEnd(cql, i, '"');
                var inner = cql.substring(i + 1, end - 1).replace("\"\"", "\"");
                tokens.add(new Token(Kind.QUOTED_IDENT, cql.substring(i, end), inner, depth, i, end));
                i = end;
                continue;
            }
            if (isUuidAt(cql, i)) {
                int end = literalEnd(cql, i + UUID_LENGTH);
                tokens.add(new Token(Kind.NUMBER, cql.substring(i, end), cql.substring(i, end),
                        depth, i, end));
                i = end;
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int end = i + 1;
                while (end < n && (Character.isLetterOrDigit(cql.charAt(end)) || cql.charAt(end) == '_')) {
                    end++;
                }
                var word = cql.substring(i, end);
                tokens.add(new Token(Kind.WORD, word, word.toUpperCase(Locale.ROOT), depth, i, end));
                i = end;
                continue;
            }
            if (Character.isDigit(c)) {
                int end = numberEnd(cql, i);
                var num = cql.substring(i, end);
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
                    throw new CqlParseException("error.cassandra.unbalanced");
                }
                tokens.add(new Token(Kind.SYMBOL, String.valueOf(c), String.valueOf(c), depth, i, i + 1));
                i++;
                continue;
            }
            tokens.add(new Token(Kind.SYMBOL, String.valueOf(c), String.valueOf(c), depth, i, i + 1));
            i++;
        }
        if (depth != 0) {
            throw new CqlParseException("error.cassandra.unbalanced");
        }
        return tokens;
    }

    /** The server ends a line comment at a lone CR; this lexer, like most, only at LF. */
    private static void rejectLoneCarriageReturn(String cql) {
        for (int i = cql.indexOf('\r'); i >= 0; i = cql.indexOf('\r', i + 1)) {
            if (i + 1 >= cql.length() || cql.charAt(i + 1) != '\n') {
                throw new CqlParseException(AMBIGUOUS);
            }
        }
    }

    private static int lineCommentEnd(String cql, int from) {
        int end = cql.indexOf('\n', from);
        if (end < 0) {
            // The server's grammar wants the line break; without it the statement does not lex.
            throw new CqlParseException(AMBIGUOUS);
        }
        return end + 1;
    }

    private static int dollarQuotedEnd(String cql, int from) {
        int end = cql.indexOf("$$", from + 2);
        if (end < 0) {
            throw new CqlParseException("error.cassandra.unbalanced");
        }
        return end + 2;
    }

    private static boolean isUuidAt(String cql, int from) {
        return from + UUID_LENGTH <= cql.length()
                && UUID.matcher(cql).region(from, from + UUID_LENGTH).matches();
    }

    /**
     * End of a digit-led literal: a number, hex blob, duration ({@code 5s}, {@code 1h30m}) or — via
     * {@link #isUuidAt} — a uuid. Anything else that runs digits into letters is refused, because
     * the server splits it ({@code 5LIMIT} is {@code 5} then {@code LIMIT}) and this lexer would not.
     */
    private static int numberEnd(String cql, int from) {
        int n = cql.length();
        int end = from + 1;
        while (end < n && (Character.isLetterOrDigit(cql.charAt(end)) || cql.charAt(end) == '.')) {
            end++;
        }
        boolean signedExponent = MANTISSA.matcher(cql).region(from, end).matches() && end + 1 < n
                && (cql.charAt(end) == '+' || cql.charAt(end) == '-')
                && Character.isDigit(cql.charAt(end + 1));
        if (signedExponent) {
            end++;
            while (end < n && (Character.isLetterOrDigit(cql.charAt(end)) || cql.charAt(end) == '.')) {
                end++;
            }
        }
        var literal = cql.substring(from, end);
        if (!NUMBER.matcher(literal).matches() && !HEX.matcher(literal).matches()
                && !DURATION.matcher(literal).matches()) {
            throw new CqlParseException(AMBIGUOUS);
        }
        return literalEnd(cql, end);
    }

    /** A literal must end where the server's token ends: not run on into a name. */
    private static int literalEnd(String cql, int end) {
        if (end < cql.length()
                && (Character.isLetterOrDigit(cql.charAt(end)) || cql.charAt(end) == '_')) {
            throw new CqlParseException(AMBIGUOUS);
        }
        return end;
    }

    private static int blockCommentEnd(String cql, int from) {
        int end = cql.indexOf("*/", from + 2);
        if (end < 0) {
            throw new CqlParseException("error.cassandra.unbalanced");
        }
        return end + 2;
    }

    /** End offset (exclusive) of a quoted run starting at {@code from}; handles {@code ''}/{@code ""} doubling. */
    private static int quotedEnd(String cql, int from, char quote) {
        int i = from + 1;
        int n = cql.length();
        while (i < n) {
            char c = cql.charAt(i);
            if (c == quote) {
                if (i + 1 < n && cql.charAt(i + 1) == quote) {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        throw new CqlParseException("error.cassandra.unbalanced");
    }
}
