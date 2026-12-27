package com.bablsoft.accessflow.core.api;

import java.text.Normalizer;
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

    /** A cell that is only a number, such as {@code -12.50} or {@code +1e3}, cannot be a formula. */
    private static final Pattern PLAIN_NUMBER =
            Pattern.compile("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?");

    private final String encoded;

    private CsvCell(String encoded) {
        this.encoded = encoded;
    }

    /**
     * Text a person or a customer database supplied: a name, an email address, a comment, statement
     * text, a result cell, a result column name.
     *
     * <p>A reader does not have to separate on commas. One that separates on {@code ;} or on tabs
     * cuts a cell at those characters whatever the quoting, and then at the line ends inside it
     * too. So the cell is checked in parts: from its beginning, and from each {@code ;}, tab,
     * carriage return and line feed in it. A part gets a single quote in front when its first
     * visible character is {@code =}, {@code +}, {@code -}, {@code @} or a compatibility form of
     * one of them, such as the full-width {@code U+FF1D}. White space, invisible characters and
     * double quotes are skipped when looking for that character, because a reader may drop them.
     *
     * <p>A cell that is only a plain decimal number is left alone: engines hand some numbers over
     * as text, and a number cannot run anything. A cell that begins with a tab or a line end gets
     * a single quote in front whatever follows.
     */
    public static CsvCell text(String value) {
        if (value == null || value.isEmpty()) {
            return EMPTY;
        }
        if (PLAIN_NUMBER.matcher(value).matches()) {
            return new CsvCell(value);
        }
        return new CsvCell(quote(withFormulasDisarmed(value)));
    }

    /**
     * A string the calling writer formed itself: a column header, an enum name it just read off an
     * enum, a hex digest, a number it formatted. Never a string that was stored or passed in,
     * however fixed its values are meant to be, and never text a person or a customer system
     * supplied.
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

    private static String withFormulasDisarmed(String value) {
        var out = new StringBuilder(value.length() + 2);
        char first = value.charAt(0);
        if (first == '\t' || first == '\r' || first == '\n') {
            out.append('\'');
        }
        int partStart = 0;
        for (int i = 0; i <= value.length(); i++) {
            boolean atEnd = i == value.length();
            if (atEnd || endsAPart(value.charAt(i))) {
                if (opensAsFormula(value, partStart, i)) {
                    out.append('\'');
                }
                out.append(value, partStart, atEnd ? i : i + 1);
                partStart = i + 1;
            }
        }
        return out.toString();
    }

    /** Where a reader that does not separate on commas may start the next cell or record. */
    private static boolean endsAPart(char c) {
        return c == ';' || c == '\t' || c == '\r' || c == '\n';
    }

    private static boolean opensAsFormula(String value, int from, int to) {
        int i = from;
        while (i < to) {
            int codePoint = value.codePointAt(i);
            if (codePoint != '"' && !mayBeDroppedByAReader(codePoint)) {
                return startsAFormula(codePoint);
            }
            i += Character.charCount(codePoint);
        }
        return false;
    }

    private static boolean startsAFormula(int codePoint) {
        if (codePoint < 0x80) {
            return isFormulaLead(codePoint);
        }
        var folded = Normalizer.normalize(Character.toString(codePoint), Normalizer.Form.NFKC);
        return !folded.isEmpty() && isFormulaLead(folded.charAt(0));
    }

    private static boolean isFormulaLead(int c) {
        return c == '=' || c == '+' || c == '-' || c == '@';
    }

    private static boolean mayBeDroppedByAReader(int codePoint) {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)
                || Character.isISOControl(codePoint)
                || Character.getType(codePoint) == Character.FORMAT;
    }

    /**
     * RFC 4180 quoting, widened by two characters: a reader that separates on commas and on
     * {@code ;} or tabs as well keeps a quoted cell whole.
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
