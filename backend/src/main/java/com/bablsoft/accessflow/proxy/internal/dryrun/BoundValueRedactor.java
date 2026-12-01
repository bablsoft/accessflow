package com.bablsoft.accessflow.proxy.internal.dryrun;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Masks the row-security values bound for the submitter in plan text shown to other people
 * (#1094): every rendering of a value — as bound, SQL-quoted ({@code ''}), backslash- or
 * JSON-escaped (also twice), {@code \}{@code uXXXX}-escaped, in any letter case — becomes
 * {@link #MARKER}, and a numeric value also masks every number equal to it (or to a
 * {@link ValueConversions#numericAliases numeric alias}). Then the text is checked again and
 * refused ({@code null}) when it still carries any word of a value, a number equal to one, or a
 * {@link ValueConversions#convertedLiteral converted literal} holding more than markers. A refused
 * {@code detail} is dropped and a refused raw plan nulled, as in #1092.
 *
 * <p>A value is matched as a whole literal: where it starts or ends with a letter or digit, its
 * neighbour must not be one, so {@code 42} never touches {@code 4200}.
 */
final class BoundValueRedactor {

    /** Stands in for a masked value; a data token like {@code $1}, deliberately not localized. */
    static final String MARKER = "<row-security>";

    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final String NOT_WORD_BEFORE = "(?<![\\p{L}\\p{N}])";
    private static final String NOT_WORD_AFTER = "(?![\\p{L}\\p{N}])";
    private static final String NOT_NUMBER_BEFORE = "(?<![\\p{L}\\p{N}.])";
    private static final String NOT_NUMBER_AFTER = "(?![\\p{L}\\p{N}]|\\.\\d)";
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final Pattern NUMERIC_VALUE =
            Pattern.compile("[+-]?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?");
    private static final Pattern NUMBER = Pattern.compile(
            "(?<![\\p{L}\\p{N}.])\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?" + NOT_WORD_AFTER);
    private static final Pattern UNICODE_ESCAPE = Pattern.compile("\\\\+[uU]([0-9a-fA-F]{4})");
    private static final Pattern HEX_ESCAPES = Pattern.compile("(?:\\\\+x[0-9a-fA-F]{2})+");
    private static final Pattern HEX_BYTE = Pattern.compile("x([0-9a-fA-F]{2})");
    private static final Pattern CONTROL_ESCAPE = Pattern.compile("\\\\+[nrtbf0]");

    private final Pattern values;
    private final Pattern words;
    private final List<BigDecimal> numbers;
    private final Pattern convertedLiteral;

    private BoundValueRedactor(Pattern values, Pattern words, List<BigDecimal> numbers,
                               Pattern convertedLiteral) {
        this.values = values;
        this.words = words;
        this.numbers = numbers;
        this.convertedLiteral = convertedLiteral;
    }

    /**
     * A redactor for {@code boundValues} as the dialect's {@code conversions} may print them, or
     * empty when one cannot be masked reliably: a type other than text, a UUID or an integral
     * number, or a value with no letter or digit. The caller then drops the text.
     */
    static Optional<BoundValueRedactor> forValues(Collection<?> boundValues,
                                                  ValueConversions conversions) {
        var texts = new LinkedHashSet<String>();
        for (var value : boundValues) {
            var text = textOf(value);
            if (text == null || !WORD.matcher(text).find()) {
                return Optional.empty();
            }
            texts.add(text);
        }
        if (texts.isEmpty()) {
            return Optional.of(new BoundValueRedactor(null, null, List.of(), null));
        }
        var ordered = new ArrayList<>(texts);
        ordered.sort(Comparator.comparingInt(String::length).reversed());
        var alternatives = new ArrayList<String>();
        var significantWords = new LinkedHashSet<String>();
        var numbers = new ArrayList<BigDecimal>();
        for (var text : ordered) {
            var number = numericValue(text);
            if (number.isPresent()) {
                // A number is checked by its value: 2 must not match the 2 of a figure like 2.5.
                numbers.add(number.get());
                numbers.addAll(conversions.numericAliases(number.get()));
                alternatives.add(NOT_NUMBER_BEFORE + tolerant(text) + NOT_NUMBER_AFTER);
            } else {
                alternatives.add(tolerant(text));
                significantWords.addAll(significantWords(text));
            }
        }
        var wordAlternatives = significantWords.stream()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .map(Pattern::quote)
                .toList();
        return Optional.of(new BoundValueRedactor(
                Pattern.compile(String.join("|", alternatives), FLAGS),
                wordAlternatives.isEmpty() ? null : Pattern.compile(NOT_WORD_BEFORE + "(?:"
                        + String.join("|", wordAlternatives) + ")" + NOT_WORD_AFTER, FLAGS),
                List.copyOf(numbers), conversions.convertedLiteral()));
    }

    /** {@code text} with every value masked, or {@code null} when a value may still show. */
    String redact(String text) {
        return text == null ? null : redact(text, UnaryOperator.identity());
    }

    /**
     * {@link #redact} for a raw plan. A JSON plan is masked only inside its string literals, so a
     * figure that happens to equal a numeric value is never rewritten into invalid JSON — the
     * check that follows refuses the plan instead.
     */
    String redactRaw(String raw) {
        if (raw == null) {
            return null;
        }
        var trimmed = raw.stripLeading();
        return trimmed.startsWith("{") || trimmed.startsWith("[")
                ? redact(raw, BoundValueRedactor::insideJsonStrings)
                : redact(raw, UnaryOperator.identity());
    }

    /**
     * Masks the values, checks the converted literals, then masks numbers by value. The literals
     * are checked before the number pass, so a number masked inside a date can never vouch for it.
     */
    private String redact(String text, UnaryOperator<UnaryOperator<String>> scope) {
        if (values == null) {
            return text;
        }
        var masked = scope.apply(this::maskValues).apply(text);
        if (holdsAConvertedLiteral(masked)) {
            return null;
        }
        if (!numbers.isEmpty()) {
            masked = scope.apply(this::maskNumbers).apply(masked);
        }
        return leaks(masked) ? null : masked;
    }

    private String maskValues(String text) {
        return values.matcher(text).replaceAll(Matcher.quoteReplacement(MARKER));
    }

    private String maskNumbers(String text) {
        return NUMBER.matcher(text).replaceAll(match -> Matcher.quoteReplacement(
                equalsANumber(match.group()) ? MARKER : match.group()));
    }

    /** Applies {@code mask} to the content of each JSON string literal, leaving the rest as is. */
    private static UnaryOperator<String> insideJsonStrings(UnaryOperator<String> mask) {
        return json -> {
            var out = new StringBuilder(json.length());
            int i = 0;
            int length = json.length();
            while (i < length) {
                char c = json.charAt(i);
                if (c != '"') {
                    out.append(c);
                    i++;
                    continue;
                }
                int end = i + 1;
                while (end < length && json.charAt(end) != '"') {
                    end += json.charAt(end) == '\\' ? 2 : 1;
                }
                out.append('"').append(mask.apply(json.substring(i + 1, Math.min(end, length))));
                if (end < length) {
                    out.append('"');
                }
                i = end + 1;
            }
            return out.toString();
        };
    }

    /** A converted literal is accepted only when nothing but markers and punctuation remain. */
    private boolean holdsAConvertedLiteral(String masked) {
        if (convertedLiteral == null) {
            return false;
        }
        var literal = convertedLiteral.matcher(masked);
        while (literal.find()) {
            var content = literal.groupCount() > 0 ? literal.group(1) : literal.group();
            if (WORD.matcher(content.replace(MARKER, " ")).find()) {
                return true;
            }
        }
        return false;
    }

    private boolean leaks(String masked) {
        var plain = decodeEscapes(masked.replace(MARKER, " "));
        if (words != null && words.matcher(plain).find()) {
            return true;
        }
        var number = NUMBER.matcher(plain);
        while (!numbers.isEmpty() && number.find()) {
            if (equalsANumber(number.group())) {
                return true;
            }
        }
        return false;
    }

    private boolean equalsANumber(String token) {
        try {
            var parsed = new BigDecimal(token);
            return numbers.stream().anyMatch(n -> n.compareTo(parsed) == 0);
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static String decodeEscapes(String text) {
        var decoded = UNICODE_ESCAPE.matcher(text).replaceAll(match -> Matcher.quoteReplacement(
                String.valueOf((char) Integer.parseInt(match.group(1), 16))));
        decoded = HEX_ESCAPES.matcher(decoded).replaceAll(
                match -> Matcher.quoteReplacement(decodeBytes(match.group())));
        return CONTROL_ESCAPE.matcher(decoded).replaceAll(" ");
    }

    /** A run of {@code \}{@code xHH} escapes as UTF-8, or byte by byte when it is not UTF-8. */
    private static String decodeBytes(String escapes) {
        var hex = HEX_BYTE.matcher(escapes);
        var bytes = new ArrayList<Byte>();
        while (hex.find()) {
            bytes.add((byte) Integer.parseInt(hex.group(1), 16));
        }
        var buffer = new byte[bytes.size()];
        for (int i = 0; i < buffer.length; i++) {
            buffer[i] = bytes.get(i);
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(buffer)).toString();
        } catch (CharacterCodingException ex) {
            return new String(buffer, StandardCharsets.ISO_8859_1);
        }
    }

    private static String textOf(Object value) {
        if (value instanceof CharSequence || value instanceof UUID || value instanceof Integer
                || value instanceof Long || value instanceof Short || value instanceof Byte
                || value instanceof BigInteger) {
            return value.toString();
        }
        return null;
    }

    /** The value's words of two or more characters — or all of them when none is that long. */
    private static Set<String> significantWords(String text) {
        var all = new LinkedHashSet<String>();
        var matcher = WORD.matcher(text);
        while (matcher.find()) {
            all.add(matcher.group());
        }
        var significant = new LinkedHashSet<String>();
        for (var word : all) {
            if (word.length() >= 2) {
                significant.add(word);
            }
        }
        return significant.isEmpty() ? all : significant;
    }

    private static Optional<BigDecimal> numericValue(String text) {
        var trimmed = text.strip();
        if (!NUMERIC_VALUE.matcher(trimmed).matches()) {
            return Optional.empty();
        }
        try {
            return Optional.of(new BigDecimal(trimmed).abs());
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }

    /** One value as a pattern that also matches its quoted, escaped and re-escaped renderings. */
    private static String tolerant(String text) {
        var pattern = new StringBuilder();
        if (isWord(text.charAt(0))) {
            pattern.append(NOT_WORD_BEFORE);
        }
        for (int i = 0; i < text.length(); i++) {
            pattern.append(tolerant(text.charAt(i)));
        }
        if (isWord(text.charAt(text.length() - 1))) {
            pattern.append(NOT_WORD_AFTER);
        }
        return "(?:" + pattern + ")";
    }

    private static String tolerant(char c) {
        return switch (c) {
            case '\'' -> "(?:''|\\\\{0,7}'|" + unicodeEscape(c) + ")";
            case '"' -> "(?:\"\"|\\\\{0,7}\"|" + unicodeEscape(c) + ")";
            // Escaping doubles a backslash, so only 1, 2, 4 or 8 of them render one; a greedier
            // match would swallow the escape of the character that follows.
            case '\\' -> "(?:\\\\{8}|\\\\{4}|\\\\{2}|\\\\|" + unicodeEscape(c) + ")";
            case '\n' -> controlChar(c, 'n');
            case '\r' -> controlChar(c, 'r');
            case '\t' -> controlChar(c, 't');
            case '\b' -> controlChar(c, 'b');
            case '\f' -> controlChar(c, 'f');
            case '\0' -> controlChar(c, '0');
            default -> isAsciiLetterOrDigit(c)
                    ? literal(c)
                    : "(?:" + literal(c) + "|" + unicodeEscape(c) + ")";
        };
    }

    private static String controlChar(char c, char escape) {
        return "(?:" + unicodeEscape(c) + "|\\\\{1,4}" + escape + "|" + literal(c) + ")";
    }

    private static String unicodeEscape(char c) {
        return "\\\\{1,4}u" + String.format(Locale.ROOT, "%04x", (int) c);
    }

    private static String literal(char c) {
        if (isAsciiLetterOrDigit(c) || c > 0x7e) {
            return String.valueOf(c);
        }
        return c < 0x20 ? String.format(Locale.ROOT, "\\x%02x", (int) c) : "\\" + c;
    }

    private static boolean isAsciiLetterOrDigit(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    private static boolean isWord(char c) {
        return Character.isLetterOrDigit(c);
    }
}
