package com.bablsoft.accessflow.core.api;

import java.time.temporal.TemporalAccessor;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * One encoded cell of a CSV export. Every export builds its cells here and nowhere else, so the
 * rule below is written once.
 *
 * <p>People open these files in a spreadsheet, and a spreadsheet reads a cell that begins with
 * {@code =}, {@code +}, {@code -} or {@code @} as a formula. Text that a person or a customer
 * database supplied therefore goes through {@link #text}, which puts a single quote in front of such
 * a cell so it stays text. A value the application produced itself (a number, a timestamp, an id,
 * an enum name) goes through {@link #of} or {@link #verbatim} and is written as it is, so a
 * negative number stays a number.
 *
 * <p>There is no factory that takes a {@code String} and trusts it by default: a string is
 * {@link #text} unless the caller says {@link #verbatim}.
 */
public final class CsvCell {

    private static final String RECORD_END = "\r\n";
    private static final CsvCell EMPTY = new CsvCell("");

    private static final char FULLWIDTH_EQUALS = 0xFF1D;
    private static final char FULLWIDTH_PLUS = 0xFF0B;
    private static final char FULLWIDTH_MINUS = 0xFF0D;
    private static final char FULLWIDTH_AT = 0xFF20;

    /** A cell that is only a number, such as {@code -12.50} or {@code +1e3}, cannot be a formula. */
    private static final Pattern PLAIN_NUMBER =
            Pattern.compile("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?");

    private final String encoded;

    private CsvCell(String encoded) {
        this.encoded = encoded;
    }

    /**
     * Text a person or a customer database supplied: a name, an email address, a comment, statement
     * text, a result cell, a result column name. The cell gets a single quote in front when
     *
     * <ul>
     *   <li>its first visible character is {@code =}, {@code +}, {@code -}, {@code @} or the
     *       full-width form of one of them. Leading white space and invisible characters are skipped
     *       first, because a reader may drop them; or</li>
     *   <li>it begins with a tab, a carriage return or a line feed.</li>
     * </ul>
     *
     * <p>A cell that is only a plain decimal number is left alone: engines hand some numbers over
     * as text, and a number cannot run anything.
     */
    public static CsvCell text(String value) {
        if (value == null || value.isEmpty()) {
            return EMPTY;
        }
        return new CsvCell(quote(opensAsFormula(value) ? "'" + value : value));
    }

    /**
     * A string the application wrote itself: a column header, an enum name kept as a string, a hex
     * digest, a number it formatted. Never pass text a person or a customer system supplied.
     */
    public static CsvCell verbatim(String value) {
        return value == null || value.isEmpty() ? EMPTY : new CsvCell(quote(value));
    }

    public static CsvCell of(Number value) {
        return value == null ? EMPTY : verbatim(value.toString());
    }

    public static CsvCell of(Boolean value) {
        return value == null ? EMPTY : verbatim(value.toString());
    }

    public static CsvCell of(UUID value) {
        return value == null ? EMPTY : verbatim(value.toString());
    }

    /** An {@code Instant}, a {@code LocalDate} or another ISO-8601 date-time. */
    public static CsvCell of(TemporalAccessor value) {
        return value == null ? EMPTY : verbatim(value.toString());
    }

    public static CsvCell of(Enum<?> value) {
        return value == null ? EMPTY : verbatim(value.name());
    }

    /** One record: the cells separated by commas and ended by CRLF. */
    public static String row(CsvCell... cells) {
        return row(List.of(cells));
    }

    /** One record: the cells separated by commas and ended by CRLF. */
    public static String row(List<CsvCell> cells) {
        var record = new StringBuilder();
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                record.append(',');
            }
            record.append(cells.get(i).encoded);
        }
        return record.append(RECORD_END).toString();
    }

    /** One record of {@link #verbatim} cells, for a header row the application defines. */
    public static String verbatimRow(String... values) {
        var cells = new CsvCell[values.length];
        for (int i = 0; i < values.length; i++) {
            cells[i] = verbatim(values[i]);
        }
        return row(cells);
    }

    /** The cell as it is written to the file, quoted where the format needs it. */
    public String encoded() {
        return encoded;
    }

    @Override
    public String toString() {
        return encoded;
    }

    private static boolean opensAsFormula(String value) {
        char first = value.charAt(0);
        if (first == '\t' || first == '\r' || first == '\n') {
            return true;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!mayBeDroppedByAReader(c)) {
                return startsAFormula(c) && !PLAIN_NUMBER.matcher(value).matches();
            }
        }
        return false;
    }

    private static boolean startsAFormula(char c) {
        return c == '=' || c == '+' || c == '-' || c == '@'
                || c == FULLWIDTH_EQUALS || c == FULLWIDTH_PLUS
                || c == FULLWIDTH_MINUS || c == FULLWIDTH_AT;
    }

    private static boolean mayBeDroppedByAReader(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c)
                || Character.isISOControl(c) || Character.getType(c) == Character.FORMAT;
    }

    /**
     * RFC 4180 quoting, widened by two characters: a semicolon and a tab are separators to some
     * readers, and an unquoted cell holding one would be split there, leaving the rest to start a
     * cell of its own.
     */
    private static String quote(String value) {
        boolean mustQuote = false;
        for (int i = 0; i < value.length() && !mustQuote; i++) {
            char c = value.charAt(i);
            mustQuote = c == ',' || c == '"' || c == '\n' || c == '\r' || c == ';' || c == '\t';
        }
        if (!mustQuote) {
            return value;
        }
        var quoted = new StringBuilder(value.length() + 2).append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"') {
                quoted.append('"');
            }
            quoted.append(c);
        }
        return quoted.append('"').toString();
    }
}
