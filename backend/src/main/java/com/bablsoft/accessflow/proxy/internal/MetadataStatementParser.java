package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.proxy.internal.MetadataStatement.Kind;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Recognises the MySQL / MariaDB metadata statements the proxy runs as reads (#1246). JSqlParser
 * has no usable syntax tree for most of them — {@code SHOW CREATE TABLE} and {@code SHOW KEYS}
 * come back as an opaque token bag, {@code SHOW COLUMNS FROM db.t} does not parse at all — so they
 * are matched here instead, against a deliberately closed grammar:
 *
 * <pre>
 * SHOW [FULL] TABLES [{FROM|IN} db] [LIKE 'pattern']
 * SHOW [FULL] {COLUMNS|FIELDS} {FROM|IN} table [LIKE 'pattern']
 * SHOW {INDEX|INDEXES|KEYS} {FROM|IN} table
 * SHOW CREATE TABLE tbl | db.tbl
 * {DESCRIBE|DESC} tbl | db.tbl
 *
 * table := db.tbl | tbl [{FROM|IN} db]
 * </pre>
 *
 * <p>Everything outside it is left to the JSqlParser path, which keeps rejecting it. The grammar is
 * narrow on purpose: no comments (MySQL executes {@code /*! … *}{@code /}), no {@code WHERE} (it
 * admits subqueries, so a read past the allow-list), ASCII only (case folding must not turn
 * {@code ſHOW} into a keyword), and identifiers from a whitelist of characters, because the gates
 * strip quotes and brackets when they compare names. A qualified table followed by another
 * {@code FROM db} is refused as well: MySQL lets the trailing database override the qualifier, so
 * the two would name different tables to the gate and to the server. The {@code LIKE} pattern is a
 * plain literal — word characters, {@code -}, {@code %} and {@code \} — because it is bound as a
 * parameter, never inlined, and a quote inside it would need the server's escaping rules to read.
 */
final class MetadataStatementParser {

    private static final Set<DbType> DIALECTS = EnumSet.of(DbType.MYSQL, DbType.MARIADB);

    private static final int MAX_STATEMENT_LENGTH = 1024;
    private static final int MAX_IDENTIFIER_LENGTH = 64;
    private static final int MAX_PATTERN_LENGTH = 128;

    private static final Set<String> RESERVED = Set.of("FROM", "IN", "LIKE", "WHERE");
    private static final Set<String> LEADING_KEYWORDS = Set.of("SHOW", "DESCRIBE", "DESC");

    private MetadataStatementParser() {
    }

    /** Whether {@code dbType} has these statements at all. */
    static boolean supports(DbType dbType) {
        return dbType != null && DIALECTS.contains(dbType);
    }

    /** The statement {@code sql} is, or empty when it is not one of the recognised forms. */
    static Optional<MetadataStatement> parse(String sql) {
        if (sql == null || sql.length() > MAX_STATEMENT_LENGTH) {
            return Optional.empty();
        }
        var tokens = tokenize(sql);
        if (tokens == null || tokens.isEmpty()) {
            return Optional.empty();
        }
        if (tokens.getLast().type() == TokenType.SEMICOLON) {
            tokens = tokens.subList(0, tokens.size() - 1);
        }
        return Optional.ofNullable(new Cursor(tokens).statement());
    }

    /**
     * Whether the first word of {@code sql}, as the server would read it, is {@code SHOW},
     * {@code DESCRIBE} or {@code DESC} — recognised or not. Leading whitespace and comments are
     * skipped, except that a MySQL / MariaDB executable comment ({@code /*! … *}{@code /},
     * {@code /*M! … *}{@code /}) is read into rather than past: the server runs its body. The
     * executor uses this to keep such a statement off every path but the metadata one.
     */
    static boolean startsLikeMetadata(String sql) {
        if (sql == null) {
            return false;
        }
        int start = firstWordStart(sql);
        int end = start;
        while (end < sql.length() && isAsciiLetter(sql.charAt(end))) {
            end++;
        }
        return LEADING_KEYWORDS.contains(sql.substring(start, end).toUpperCase(Locale.ROOT));
    }

    private static int firstWordStart(String sql) {
        int i = 0;
        int n = sql.length();
        boolean insideExecutableComment = false;
        while (i < n) {
            char c = sql.charAt(i);
            if (Character.isWhitespace(c) || Character.isSpaceChar(c)) {
                i++;
            } else if (insideExecutableComment && sql.startsWith("*/", i)) {
                insideExecutableComment = false;
                i += 2;
            } else if (sql.startsWith("/*", i)) {
                int body = executableCommentBody(sql, i);
                if (body >= 0) {
                    insideExecutableComment = true;
                    i = body;
                    continue;
                }
                int close = sql.indexOf("*/", i + 2);
                if (close < 0) {
                    return n;
                }
                i = close + 2;
            } else if (c == '#' || sql.startsWith("--", i)) {
                int newline = sql.indexOf('\n', i);
                if (newline < 0) {
                    return n;
                }
                i = newline + 1;
            } else {
                return i;
            }
        }
        return n;
    }

    /**
     * Where the body of the executable comment opening at {@code open} starts — past {@code /*!} or
     * {@code /*M!} and its optional version number — or {@code -1} for an ordinary comment.
     */
    private static int executableCommentBody(String sql, int open) {
        int i = open + 2;
        int n = sql.length();
        if (i < n && (sql.charAt(i) == 'M' || sql.charAt(i) == 'm')) {
            i++;
        }
        if (i >= n || sql.charAt(i) != '!') {
            return -1;
        }
        i++;
        while (i < n && sql.charAt(i) >= '0' && sql.charAt(i) <= '9') {
            i++;
        }
        return i;
    }

    private enum TokenType {
        WORD,
        QUOTED,
        DOT,
        STRING,
        SEMICOLON
    }

    private record Token(TokenType type, String text, int start, int end) {
    }

    /** The tokens of {@code sql}, or {@code null} when it holds a character the grammar has no use for. */
    private static List<Token> tokenize(String sql) {
        var tokens = new ArrayList<Token>();
        int n = sql.length();
        int i = 0;
        while (i < n) {
            char c = sql.charAt(i);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                i++;
            } else if (isWordChar(c)) {
                int end = i + 1;
                while (end < n && isWordChar(sql.charAt(end))) {
                    end++;
                }
                tokens.add(new Token(TokenType.WORD, sql.substring(i, end), i, end));
                i = end;
            } else if (c == '.') {
                tokens.add(new Token(TokenType.DOT, ".", i, i + 1));
                i++;
            } else if (c == ';') {
                tokens.add(new Token(TokenType.SEMICOLON, ";", i, i + 1));
                i++;
            } else if (c == '`' || c == '\'') {
                int close = sql.indexOf(c, i + 1);
                if (close < 0) {
                    return null;
                }
                var body = sql.substring(i + 1, close);
                boolean quotedIdentifier = c == '`';
                if (!isValidBody(body, quotedIdentifier)) {
                    return null;
                }
                tokens.add(new Token(quotedIdentifier ? TokenType.QUOTED : TokenType.STRING, body, i,
                        close + 1));
                i = close + 1;
            } else {
                return null;
            }
        }
        return tokens;
    }

    private static boolean isValidBody(String body, boolean quotedIdentifier) {
        int max = quotedIdentifier ? MAX_IDENTIFIER_LENGTH : MAX_PATTERN_LENGTH;
        if (body.isEmpty() || body.length() > max) {
            return false;
        }
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            boolean allowed = isWordChar(c) || c == '-'
                    || (!quotedIdentifier && (c == '%' || c == '\\'));
            if (!allowed) {
                return false;
            }
        }
        return true;
    }

    private static boolean isWordChar(char c) {
        return isAsciiLetter(c) || (c >= '0' && c <= '9') || c == '_' || c == '$';
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    /** A table as written: the optional database and the table name. */
    private record TableName(String schema, String table) {
    }

    /** Walks the tokens once; every method returns {@code null} the moment the grammar is left. */
    private static final class Cursor {

        private final List<Token> tokens;
        private int position;

        Cursor(List<Token> tokens) {
            this.tokens = tokens;
        }

        MetadataStatement statement() {
            MetadataStatement statement;
            if (keyword("SHOW")) {
                statement = show();
            } else if (keyword("DESCRIBE") || keyword("DESC")) {
                var name = tableReference();
                statement = name == null ? null
                        : new MetadataStatement(Kind.DESCRIBE, name.schema(), name.table(), null, false);
            } else {
                return null;
            }
            return position == tokens.size() ? statement : null;
        }

        private MetadataStatement show() {
            boolean full = keyword("FULL");
            if (keyword("TABLES")) {
                String schema = null;
                if (from()) {
                    schema = identifier();
                    if (schema == null) {
                        return null;
                    }
                }
                return withOptionalLike(Kind.SHOW_TABLES, new TableName(schema, null), full);
            }
            if (keyword("COLUMNS") || keyword("FIELDS")) {
                var name = from() ? tableSpecification() : null;
                return name == null ? null : withOptionalLike(Kind.SHOW_COLUMNS, name, full);
            }
            if (full) {
                return null;
            }
            if (keyword("INDEX") || keyword("INDEXES") || keyword("KEYS")) {
                var name = from() ? tableSpecification() : null;
                return name == null ? null
                        : new MetadataStatement(Kind.SHOW_INDEX, name.schema(), name.table(), null, false);
            }
            if (keyword("CREATE") && keyword("TABLE")) {
                var name = tableReference();
                return name == null ? null
                        : new MetadataStatement(Kind.SHOW_CREATE_TABLE, name.schema(), name.table(), null,
                                false);
            }
            return null;
        }

        private MetadataStatement withOptionalLike(Kind kind, TableName name, boolean full) {
            String pattern = null;
            if (keyword("LIKE")) {
                var token = peek();
                if (token == null || token.type() != TokenType.STRING) {
                    return null;
                }
                pattern = token.text();
                position++;
            }
            return new MetadataStatement(kind, name.schema(), name.table(), pattern, full);
        }

        /** {@code db.tbl}, or {@code tbl} with an optional trailing {@code FROM db} — never both. */
        private TableName tableSpecification() {
            var name = tableReference();
            if (name == null || name.schema() != null || !from()) {
                return name;
            }
            var schema = identifier();
            return schema == null ? null : new TableName(schema, name.table());
        }

        /** {@code tbl} or {@code db.tbl}, with nothing but the dot between the two names. */
        private TableName tableReference() {
            var first = peek();
            var name = identifier();
            if (name == null) {
                return null;
            }
            var dot = peek();
            if (dot == null || dot.type() != TokenType.DOT) {
                return new TableName(null, name);
            }
            position++;
            var second = peek();
            var table = identifier();
            if (table == null || first.end() != dot.start() || dot.end() != second.start()) {
                return null;
            }
            return new TableName(name, table);
        }

        private boolean from() {
            return keyword("FROM") || keyword("IN");
        }

        private boolean keyword(String word) {
            var token = peek();
            if (token != null && token.type() == TokenType.WORD
                    && token.text().toUpperCase(Locale.ROOT).equals(word)) {
                position++;
                return true;
            }
            return false;
        }

        private String identifier() {
            var token = peek();
            if (token == null) {
                return null;
            }
            boolean bare = token.type() == TokenType.WORD && isBareIdentifier(token.text());
            if (!bare && token.type() != TokenType.QUOTED) {
                return null;
            }
            position++;
            return token.text();
        }

        private Token peek() {
            return position < tokens.size() ? tokens.get(position) : null;
        }

        private static boolean isBareIdentifier(String word) {
            if (word.length() > MAX_IDENTIFIER_LENGTH || RESERVED.contains(word.toUpperCase(Locale.ROOT))) {
                return false;
            }
            for (int i = 0; i < word.length(); i++) {
                char c = word.charAt(i);
                if (c < '0' || c > '9') {
                    return true;
                }
            }
            return false;
        }
    }
}
