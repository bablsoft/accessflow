package com.bablsoft.accessflow.apigov.internal;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Reads which root fields a GraphQL document selects, and whether it is a query or a mutation.
 *
 * <p>It answers only for a document it can read with certainty: exactly one operation whose root
 * selection is plain fields. Anything else — several operations, a fragment spread at the root, text
 * the lexer does not know — gives an empty result, and the caller treats that as "not the operation
 * it claims to be". Refusing is always safe here; guessing is not, because the upstream server is
 * what finally reads the document.
 */
final class GraphQlDocumentInspector {

    /** {@code operationType} is {@code query}, {@code mutation} or {@code subscription}. */
    record Document(String operationType, Set<String> rootFields) {
    }

    private static final Set<String> OPERATION_TYPES = Set.of("query", "mutation", "subscription");

    private GraphQlDocumentInspector() {
    }

    static Optional<Document> inspect(String document) {
        if (document == null || document.isBlank()) {
            return Optional.empty();
        }
        var tokens = tokenize(document);
        if (tokens == null) {
            return Optional.empty();
        }
        try {
            return new Reader(tokens).read();
        } catch (UnreadableException ex) {
            return Optional.empty();
        }
    }

    /**
     * The names of the fields the document gives an alias, anywhere in it: operations, nested
     * selections and fragments. An alias changes the key a field has in the response. Empty when the
     * text cannot be read with certainty.
     *
     * <p>Arguments, variable definitions and input values are always inside parentheses, so a colon
     * outside them can only separate an alias from its field.
     */
    static Optional<Set<String>> aliasedFields(String document) {
        var tokens = document == null ? null : tokenize(document);
        if (tokens == null) {
            return Optional.empty();
        }
        var aliased = new LinkedHashSet<String>();
        var closers = new ArrayList<String>();
        int valueDepth = 0;
        for (int i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            switch (token) {
                case "(" -> {
                    closers.add(")");
                    valueDepth++;
                }
                case "[" -> {
                    closers.add("]");
                    valueDepth++;
                }
                case "{" -> closers.add("}");
                case ")", "]", "}" -> {
                    if (closers.isEmpty() || !closers.removeLast().equals(token)) {
                        return Optional.empty();
                    }
                    if (!token.equals("}")) {
                        valueDepth--;
                    }
                }
                case ":" -> {
                    if (valueDepth == 0) {
                        if (i == 0 || i + 1 >= tokens.size() || !isName(tokens.get(i - 1))
                                || !isName(tokens.get(i + 1))) {
                            return Optional.empty();
                        }
                        aliased.add(tokens.get(i + 1));
                    }
                }
                default -> { /* a name, value or other punctuator */ }
            }
        }
        return closers.isEmpty() ? Optional.of(aliased) : Optional.empty();
    }

    /** Thrown inside the reader for a shape it does not model; never leaves this class. */
    private static final class UnreadableException extends RuntimeException {
        UnreadableException() {
            super(null, null, false, false);
        }
    }

    private static final class Reader {
        private final List<String> tokens;
        private int pos;

        Reader(List<String> tokens) {
            this.tokens = tokens;
        }

        Optional<Document> read() {
            Document found = null;
            while (pos < tokens.size()) {
                var token = tokens.get(pos);
                if (token.equals("fragment")) {
                    pos++;
                    skipTo("{");
                    skipBalanced();
                    continue;
                }
                String type;
                if (token.equals("{")) {
                    type = "query";
                } else if (OPERATION_TYPES.contains(token)) {
                    type = token;
                    pos++;
                    skipTo("{");
                } else {
                    throw new UnreadableException();
                }
                if (found != null) {
                    throw new UnreadableException(); // two operations: operationName would choose
                }
                found = new Document(type, rootFields());
            }
            return Optional.ofNullable(found);
        }

        /** Advances to the next {@code target} at this depth, stepping over variables and directives. */
        private void skipTo(String target) {
            while (pos < tokens.size() && !tokens.get(pos).equals(target)) {
                var token = tokens.get(pos);
                if (token.equals("(") || token.equals("[")) {
                    skipBalanced();
                } else if (token.equals("}") || token.equals(")") || token.equals("]")) {
                    throw new UnreadableException();
                } else {
                    pos++;
                }
            }
            if (pos >= tokens.size()) {
                throw new UnreadableException();
            }
        }

        private Set<String> rootFields() {
            pos++; // the opening brace
            var fields = new LinkedHashSet<String>();
            while (true) {
                var token = next();
                if (token.equals("}")) {
                    break;
                }
                if (!isName(token)) {
                    throw new UnreadableException(); // a fragment spread or anything else
                }
                var field = token;
                if (peek(":")) {
                    pos++;
                    field = next();
                    if (!isName(field)) {
                        throw new UnreadableException();
                    }
                }
                fields.add(field);
                if (peek("(")) {
                    skipBalanced();
                }
                while (peek("@")) {
                    pos++;
                    if (!isName(next())) {
                        throw new UnreadableException();
                    }
                    if (peek("(")) {
                        skipBalanced();
                    }
                }
                if (peek("{")) {
                    skipBalanced();
                }
            }
            if (fields.isEmpty()) {
                throw new UnreadableException();
            }
            return fields;
        }

        private void skipBalanced() {
            var closers = new ArrayList<String>();
            do {
                var token = next();
                switch (token) {
                    case "(" -> closers.add(")");
                    case "[" -> closers.add("]");
                    case "{" -> closers.add("}");
                    case ")", "]", "}" -> {
                        if (closers.isEmpty() || !closers.removeLast().equals(token)) {
                            throw new UnreadableException();
                        }
                    }
                    default -> { /* a name, value or punctuator inside the brackets */ }
                }
            } while (!closers.isEmpty());
        }

        private String next() {
            if (pos >= tokens.size()) {
                throw new UnreadableException();
            }
            return tokens.get(pos++);
        }

        private boolean peek(String expected) {
            return pos < tokens.size() && tokens.get(pos).equals(expected);
        }
    }

    private static boolean isName(String token) {
        char first = token.charAt(0);
        return first == '_' || isAsciiLetter(first);
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isNameChar(char c) {
        return c == '_' || isAsciiLetter(c) || (c >= '0' && c <= '9');
    }

    /** Null when the text holds a character or an unterminated string the GraphQL lexer has no rule for. */
    private static List<String> tokenize(String text) {
        var tokens = new ArrayList<String>();
        int i = 0;
        int n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == ',' || c == '\uFEFF') {
                i++;
            } else if (c == '#') {
                while (i < n && text.charAt(i) != '\n' && text.charAt(i) != '\r') {
                    i++;
                }
            } else if (c == '"') {
                i = endOfString(text, i);
                if (i < 0) {
                    return null;
                }
                tokens.add("\"");
            } else if (c == '.') {
                if (!text.startsWith("...", i)) {
                    return null;
                }
                tokens.add("...");
                i += 3;
            } else if ("{}()[]:=@!$&|".indexOf(c) >= 0) {
                tokens.add(String.valueOf(c));
                i++;
            } else if (isNameChar(c) || c == '-') {
                int start = i;
                i++;
                // A number may carry a fraction, an exponent and a sign; none of them is punctuation.
                boolean number = c == '-' || (c >= '0' && c <= '9');
                while (i < n && (isNameChar(text.charAt(i))
                        || (number && ".+-".indexOf(text.charAt(i)) >= 0))) {
                    i++;
                }
                tokens.add(text.substring(start, i));
            } else {
                return null;
            }
        }
        return tokens;
    }

    /** Index just past the string starting at {@code start}, or -1 when it never closes. */
    private static int endOfString(String text, int start) {
        int n = text.length();
        if (text.startsWith("\"\"\"", start)) {
            int i = start + 3;
            while (i < n) {
                if (text.startsWith("\\\"\"\"", i)) {
                    i += 4;
                } else if (text.startsWith("\"\"\"", i)) {
                    return i + 3;
                } else {
                    i++;
                }
            }
            return -1;
        }
        int i = start + 1;
        while (i < n) {
            char c = text.charAt(i);
            if (c == '\\') {
                i += 2;
            } else if (c == '"') {
                return i + 1;
            } else if (c == '\n' || c == '\r') {
                return -1;
            } else {
                i++;
            }
        }
        return -1;
    }
}
