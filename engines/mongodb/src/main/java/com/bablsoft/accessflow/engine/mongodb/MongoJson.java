package com.bablsoft.accessflow.engine.mongodb;

import org.bson.Document;
import tools.jackson.core.json.JsonReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Relaxed JSON ⇄ BSON helpers for the MongoDB query parser. Parsing accepts the mongo-shell dialect
 * (single quotes, unquoted property names, comments, trailing commas) which is a superset of strict
 * JSON, so the JSON-command form parses through the same path. Inputs that use shell extended-JSON
 * constructors ({@code ObjectId(...)}, {@code ISODate(...)}, {@code new Date(...)},
 * {@code NumberLong(...)}, {@code NumberDecimal(...)}, {@code UUID(...)}) or the canonical
 * {@code $oid} / {@code $date} forms — which the relaxed Jackson reader cannot parse — fall back to
 * MongoDB's own lenient JSON reader. The output is {@link Document} (objects) / {@link List}
 * (arrays) / scalars — directly consumable by the MongoDB driver as filters, updates, and documents.
 * No JavaScript is ever evaluated; query operators that execute server-side JS or write outside the
 * audited path are rejected up front.
 */
final class MongoJson {

    /** Operators that execute arbitrary JS or exfiltrate writes outside the governed path. */
    private static final Set<String> FORBIDDEN_OPERATORS =
            Set.of("$where", "$function", "$accumulator", "$out", "$merge");

    /** A bare number as MongoDB's reader scans one; anything else numeric-looking is ambiguous. */
    private static final Pattern NUMBER = Pattern.compile("-?\\d+(\\.\\d+)?([eE][-+]?\\d+)?");

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(JsonReadFeature.ALLOW_SINGLE_QUOTES)
            .enable(JsonReadFeature.ALLOW_UNQUOTED_PROPERTY_NAMES)
            .enable(JsonReadFeature.ALLOW_JAVA_COMMENTS)
            .enable(JsonReadFeature.ALLOW_TRAILING_COMMA)
            .build();

    private MongoJson() {
    }

    /** Parse a single JSON/relaxed-JSON value into a BSON-friendly object tree. */
    static Object parseValue(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return toBson(MAPPER.readTree(raw));
        } catch (RuntimeException jacksonFailure) {
            // Shell extended-JSON constructors (ObjectId(...), ISODate(...), new Date(...),
            // NumberLong(...), NumberDecimal(...), UUID(...)) and canonical $oid / $date forms are
            // not parseable by the relaxed Jackson reader. Retry with MongoDB's own lenient reader,
            // which understands them and yields driver-native BSON types (ObjectId, Date,
            // Decimal128, Long) the executor hands straight to insertOne/insertMany.
            return parseExtendedJson(raw);
        }
    }

    /**
     * Read one value with MongoDB's lenient reader, which only reads documents: the value is
     * wrapped as the first member of one, followed by a sentinel member.
     *
     * <p>The reader is lenient in ways that matter here. It does not require commas, and it does
     * not notice text left over after the document closes. So the raw text could otherwise add
     * members beside the wrapped value, replace it, or close the wrapper early and leave the rest
     * unread — and what ran would not be what was written. Both member names are random per call,
     * so the text cannot name them; unless the result is exactly those two members, in order, the
     * reader did not consume the text as one value, and it is refused.
     */
    private static Object parseExtendedJson(String raw) {
        requireExplicitSeparators(raw);
        var nonce = UUID.randomUUID().toString().replace("-", "");
        var valueKey = "__af_value_" + nonce;
        var endKey = "__af_end_" + nonce;
        Document wrapper;
        try {
            wrapper = Document.parse("{\"" + valueKey + "\": " + raw + "\n, \"" + endKey
                    + "\": true}");
        } catch (RuntimeException bsonFailure) {
            throw new MongoParseException("error.mongo.invalid_json", raw.strip());
        }
        if (!List.copyOf(wrapper.keySet()).equals(List.of(valueKey, endKey))
                || !Boolean.TRUE.equals(wrapper.get(endKey))) {
            throw new MongoParseException("error.mongo.invalid_json", raw.strip());
        }
        return wrapper.get(valueKey);
    }

    /**
     * Refuse text the lenient reader would accept but read differently from how it is written.
     * It treats a comma as optional, so {@code [100 -90]} is two numbers to it and one to anyone
     * reading the subtraction; and it skips everything inside a bare {@code Date(…)} call,
     * brackets included. Requiring a separator between values, plain numbers and identifiers as
     * the only bare words, and {@code new} before {@code Date(}, leaves nothing to read two ways.
     */
    private static void requireExplicitSeparators(String raw) {
        boolean afterValue = false;
        String previousWord = null;
        boolean previousWordFollowsNew = false;
        int i = 0;
        while (i < raw.length()) {
            char c = raw.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            int past = skipLiteral(raw, i);
            boolean literal = past > i;
            boolean word = !literal && !isPunctuation(c);
            if (word) {
                past = i;
                while (past < raw.length() && !endsWord(raw.charAt(past))) {
                    past++;
                }
            }
            var token = literal || word ? raw.substring(i, past) : String.valueOf(c);
            boolean opensValue = literal || word || c == '{' || c == '[';
            boolean continuesNew = word && "new".equals(previousWord);
            boolean callsPreviousWord = c == '(' && previousWord != null;
            if (afterValue && (opensValue && !continuesNew || c == '(' && !callsPreviousWord)
                    || word && !isPlainWord(token)
                    || c == '(' && "Date".equals(previousWord) && !previousWordFollowsNew) {
                throw new MongoParseException("error.mongo.invalid_json", raw.strip());
            }
            afterValue = literal || word || c == '}' || c == ']' || c == ')';
            previousWordFollowsNew = continuesNew;
            previousWord = word ? token : null;
            i = literal || word ? past : i + 1;
        }
    }

    private static boolean isPunctuation(char c) {
        return c == '{' || c == '}' || c == '[' || c == ']' || c == '(' || c == ')'
                || c == ',' || c == ':';
    }

    private static boolean endsWord(char c) {
        return Character.isWhitespace(c) || isPunctuation(c) || c == '\'' || c == '"' || c == '/';
    }

    /** A number, or an identifier such as a key, {@code true}, {@code ObjectId} or {@code -Infinity}. */
    private static boolean isPlainWord(String word) {
        if (NUMBER.matcher(word).matches()) {
            return true;
        }
        var name = word.startsWith("-") ? word.substring(1) : word;
        if (name.isEmpty() || Character.isDigit(name.charAt(0))) {
            return false;
        }
        return name.chars().allMatch(ch -> Character.isLetterOrDigit(ch) || ch == '_' || ch == '$');
    }

    /** Parse a value that must be a JSON object, returning it as a {@link Document}. */
    static Document parseDocument(String raw) {
        var value = parseValue(raw);
        if (value == null) {
            return null;
        }
        if (!(value instanceof Document doc)) {
            throw new MongoParseException("error.mongo.expected_object");
        }
        return doc;
    }

    /** Parse a value that must be a JSON array of objects (e.g. an aggregation pipeline). */
    static List<Document> parseDocumentArray(String raw) {
        var value = parseValue(raw);
        if (!(value instanceof List<?> list)) {
            throw new MongoParseException("error.mongo.expected_array");
        }
        var docs = new ArrayList<Document>(list.size());
        for (var element : list) {
            if (!(element instanceof Document doc)) {
                throw new MongoParseException("error.mongo.expected_object");
            }
            docs.add(doc);
        }
        return docs;
    }

    static Object toBson(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isObject()) {
            var doc = new Document();
            for (var entry : node.properties()) {
                doc.put(entry.getKey(), toBson(entry.getValue()));
            }
            return doc;
        }
        if (node.isArray()) {
            var list = new ArrayList<>(node.size());
            for (var element : node) {
                list.add(toBson(element));
            }
            return list;
        }
        if (node.isBoolean()) {
            return node.booleanValue();
        }
        if (node.isInt() || node.isLong() || node.isShort()) {
            long v = node.longValue();
            if (v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE) {
                return (int) v;
            }
            return v;
        }
        if (node.isNumber()) {
            // Doubles / decimals — keep precision via BigDecimal where the value is non-integral.
            double d = node.doubleValue();
            if (node.isBigDecimal() || node.isFloat() || node.isDouble()) {
                return d;
            }
            return BigDecimal.valueOf(d);
        }
        return node.asString();
    }

    /**
     * Recursively reject any forbidden operator (server-side JS, {@code $out}/{@code $merge}) in a
     * parsed value tree. Walks {@link Document}s and {@link List}s.
     */
    static void assertNoForbiddenOperators(Object value) {
        if (value instanceof Document doc) {
            for (var entry : doc.entrySet()) {
                var key = entry.getKey();
                if (key != null && FORBIDDEN_OPERATORS.contains(key.toLowerCase(Locale.ROOT))) {
                    throw new MongoParseException("error.mongo.forbidden_operator", key);
                }
                assertNoForbiddenOperators(entry.getValue());
            }
        } else if (value instanceof Map<?, ?> map) {
            for (var entry : map.entrySet()) {
                if (entry.getKey() instanceof String key
                        && FORBIDDEN_OPERATORS.contains(key.toLowerCase(Locale.ROOT))) {
                    throw new MongoParseException("error.mongo.forbidden_operator", key);
                }
                assertNoForbiddenOperators(entry.getValue());
            }
        } else if (value instanceof List<?> list) {
            for (var element : list) {
                assertNoForbiddenOperators(element);
            }
        }
    }

    /**
     * The index just past the string or regex literal that starts at {@code start}, or
     * {@code start} itself when no literal starts there.
     *
     * <p>Every scanner in this parser goes through here, so they all agree with the two JSON
     * readers on where a literal ends. That agreement is a security property, not a convenience:
     * inside a literal, brackets, separators and comment markers are data. A scanner that read
     * {@code /"/} or {@code /^a\//} differently from the reader that later interprets it could be
     * steered into running a filter other than the one a reviewer was shown.
     *
     * <p>A {@code /} here always opens a regex: comments are removed first by
     * {@link #stripComments}, and the dialect has no division. The literal ends at the first
     * unescaped delimiter, which is how MongoDB's own reader scans it.
     */
    static int skipLiteral(String text, int start) {
        char open = text.charAt(start);
        if (open != '\'' && open != '"' && open != '/') {
            return start;
        }
        boolean regex = open == '/';
        boolean inClass = false;
        int i = start + 1;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '\\') {
                // An escaped line break is still a line break: the regex would span lines.
                if (regex && i + 1 < text.length() && isLineTerminator(text.charAt(i + 1))) {
                    throw new MongoParseException("error.mongo.invalid_regex");
                }
                i += 2;
                continue;
            }
            if (regex) {
                // MongoDB's reader ends a regex at the first unescaped slash; JavaScript does not
                // end one inside [...] and never lets one span lines. Text the two would read
                // differently is refused rather than read either way.
                if (isLineTerminator(c) || c == '/' && inClass) {
                    throw new MongoParseException("error.mongo.invalid_regex");
                }
                inClass = c == '[' || inClass && c != ']';
            }
            if (c == open) {
                i++;
                // Regex flags (/…/i) are part of the literal.
                while (regex && i < text.length() && Character.isLetter(text.charAt(i))) {
                    i++;
                }
                return i;
            }
            i++;
        }
        throw new MongoParseException("error.mongo.unbalanced");
    }

    /**
     * The four characters JavaScript ends a line — and so a {@code //} comment — at: LF, CR, and
     * the Unicode line and paragraph separators (U+2028, U+2029).
     */
    private static boolean isLineTerminator(char c) {
        return c == '\n' || c == '\r' || c == 0x2028 || c == 0x2029;
    }

    /**
     * Remove {@code //} line comments and {@code /* … *}{@code /} block comments that sit outside
     * string and regex literals. Each comment becomes a single space so the tokens around it never
     * fuse; a line comment keeps its line break. Runs before anything else reads the query.
     */
    static String stripComments(String text) {
        var out = new StringBuilder(text.length());
        int i = 0;
        int len = text.length();
        while (i < len) {
            char c = text.charAt(i);
            char next = i + 1 < len ? text.charAt(i + 1) : 0;
            if (c == '/' && next == '/') {
                while (i < len && !isLineTerminator(text.charAt(i))) {
                    i++;
                }
                out.append(' ');
            } else if (c == '/' && next == '*') {
                int close = text.indexOf("*/", i + 2);
                if (close < 0) {
                    throw new MongoParseException("error.mongo.unbalanced");
                }
                out.append(' ');
                i = close + 2;
            } else {
                int past = Math.max(skipLiteral(text, i), i + 1);
                out.append(text, i, past);
                i = past;
            }
        }
        return out.toString();
    }

    /**
     * Split a submission into statements on top-level semicolons. Blank statements (a trailing
     * {@code ;}) are dropped.
     */
    static List<String> splitStatements(String text) {
        return splitTopLevel(text, ';').stream().filter(piece -> !piece.isEmpty()).toList();
    }

    /**
     * Split a shell argument list on top-level commas. Returns an empty list for blank input. A
     * trailing comma is allowed; an empty argument between two commas is not.
     */
    static List<String> splitArgs(String args) {
        if (args == null || args.isBlank()) {
            return new ArrayList<>();
        }
        var pieces = splitTopLevel(args, ',');
        if (pieces.get(pieces.size() - 1).isEmpty()) {
            pieces.remove(pieces.size() - 1);
        }
        if (pieces.contains("")) {
            // "f(a, , b)" would shift b into the wrong position — an options document read as
            // nothing at all.
            throw new MongoParseException("error.mongo.invalid_json", args.strip());
        }
        return pieces;
    }

    /**
     * Split on a separator wherever it sits outside every {@code {}} / {@code []} / {@code ()} pair
     * and outside every literal. Brackets must balance and may never close more than was opened:
     * text that does either is rejected instead of being split somewhere a reader would not expect.
     */
    private static List<String> splitTopLevel(String text, char separator) {
        var pieces = new ArrayList<String>();
        int depth = 0;
        int start = 0;
        int i = 0;
        while (i < text.length()) {
            int past = skipLiteral(text, i);
            if (past > i) {
                i = past;
                continue;
            }
            char c = text.charAt(i);
            if (c == '{' || c == '[' || c == '(') {
                depth++;
            } else if (c == '}' || c == ']' || c == ')') {
                depth--;
                if (depth < 0) {
                    throw new MongoParseException("error.mongo.unbalanced");
                }
            } else if (c == separator && depth == 0) {
                pieces.add(text.substring(start, i).strip());
                start = i + 1;
            }
            i++;
        }
        if (depth != 0) {
            throw new MongoParseException("error.mongo.unbalanced");
        }
        pieces.add(text.substring(start).strip());
        return pieces;
    }
}
