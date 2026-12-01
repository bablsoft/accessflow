package com.bablsoft.accessflow.proxy.internal.dryrun;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Masks the row-security values bound for the submitter in plan text shown to other people
 * (#1094): every rendering of a value — as bound, SQL-quoted ({@code ''}), backslash- or
 * JSON-escaped (also twice), {@code \}{@code uXXXX}-escaped, in any letter case — becomes
 * {@link #MARKER}, and a numeric value also masks every number numerically equal to it. Then the
 * text is checked again and refused ({@code null}) when it still carries any word of a value, a
 * number equal to one, or a span of the dialect's {@code unredactedLiteral} pattern holding no
 * marker. A refused {@code detail} is dropped and a refused raw plan nulled, as in #1092.
 *
 * <p>A value is matched as a whole literal: where it starts or ends with a letter or digit, its
 * neighbour must not be one, so {@code 42} never touches {@code 4200}.
 */
public final class BoundValueRedactor {

    /** Stands in for a masked value; a data token like {@code $1}, deliberately not localized. */
    public static final String MARKER = "<row-security>";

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
    private static final Pattern HEX_ESCAPE = Pattern.compile("\\\\+x([0-9a-fA-F]{2})");
    private static final Pattern CONTROL_ESCAPE = Pattern.compile("\\\\+[nrtbf0]");

    private final Pattern values;
    private final Pattern words;
    private final List<BigDecimal> numbers;
    private final Pattern unredactedLiteral;

    private BoundValueRedactor(Pattern values, Pattern words, List<BigDecimal> numbers,
                               Pattern unredactedLiteral) {
        this.values = values;
        this.words = words;
        this.numbers = numbers;
        this.unredactedLiteral = unredactedLiteral;
    }

    /**
     * A redactor for {@code boundValues}, or empty when one cannot be masked reliably: a type other
     * than text, a UUID or an integral number, or a value with no letter or digit. The caller then
     * drops the text. {@code unredactedLiteral} (nullable) marks dialect renderings the value may
     * have been converted into; a match without a marker in it refuses the text.
     */
    public static Optional<BoundValueRedactor> forValues(Collection<?> boundValues,
                                                         Pattern unredactedLiteral) {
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
                List.copyOf(numbers), unredactedLiteral));
    }

    /** {@code text} with every value masked, or {@code null} when a value may still show. */
    public String redact(String text) {
        if (text == null) {
            return null;
        }
        var masked = mask(text);
        return leaks(masked) ? null : masked;
    }

    /**
     * {@link #redact} for a raw plan. A JSON plan is masked only inside its string literals, so a
     * figure that happens to equal a numeric value is never rewritten into invalid JSON — the
     * check that follows refuses the plan instead.
     */
    public String redactRaw(String raw) {
        if (raw == null) {
            return null;
        }
        var trimmed = raw.stripLeading();
        var masked = trimmed.startsWith("{") || trimmed.startsWith("[")
                ? maskJsonStrings(raw)
                : mask(raw);
        return leaks(masked) ? null : masked;
    }

    private String mask(String text) {
        if (values == null) {
            return text;
        }
        var masked = values.matcher(text).replaceAll(Matcher.quoteReplacement(MARKER));
        if (numbers.isEmpty()) {
            return masked;
        }
        return NUMBER.matcher(masked).replaceAll(match -> equalsANumber(match.group())
                ? Matcher.quoteReplacement(MARKER)
                : Matcher.quoteReplacement(match.group()));
    }

    private String maskJsonStrings(String json) {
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
            out.append('"').append(mask(json.substring(i + 1, Math.min(end, length))));
            if (end < length) {
                out.append('"');
            }
            i = end + 1;
        }
        return out.toString();
    }

    private boolean leaks(String masked) {
        if (values == null) {
            return false;
        }
        if (unredactedLiteral != null) {
            var literal = unredactedLiteral.matcher(masked);
            while (literal.find()) {
                if (!literal.group().contains(MARKER)) {
                    return true;
                }
            }
        }
        var plain = decodeEscapes(masked.replace(MARKER, " "));
        if (words != null && words.matcher(plain).find()) {
            return true;
        }
        if (!numbers.isEmpty()) {
            var number = NUMBER.matcher(plain);
            while (number.find()) {
                if (equalsANumber(number.group())) {
                    return true;
                }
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
        decoded = HEX_ESCAPE.matcher(decoded).replaceAll(match -> Matcher.quoteReplacement(
                String.valueOf((char) Integer.parseInt(match.group(1), 16))));
        return CONTROL_ESCAPE.matcher(decoded).replaceAll(" ");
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
            case '\\' -> "(?:\\\\{1,8}|" + unicodeEscape(c) + ")";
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
