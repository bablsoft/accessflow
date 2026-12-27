package com.bablsoft.accessflow.core.api;

import com.bablsoft.accessflow.CsvTestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class CsvCellTest {

    private static final String NO_BREAK_SPACE = Character.toString(0x00A0);
    private static final String ZERO_WIDTH_SPACE = Character.toString(0x200B);
    private static final String NUL = Character.toString(0x0000);
    /** An invisible character outside the basic plane, so it takes two chars in a string. */
    private static final String LANGUAGE_TAG = Character.toString(0xE0001);
    private static final String EM_DASH = Character.toString(0x2014);
    private static final String MINUS_SIGN = Character.toString(0x2212);
    private static final Pattern PLAIN_NUMBER =
            Pattern.compile("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?");

    @ParameterizedTest
    @NullAndEmptySource
    void anAbsentValueIsAnEmptyCell(String value) {
        assertThat(CsvCell.text(value).encoded()).isEmpty();
        assertThat(CsvCell.verbatim(value).encoded()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"plain", "alice@example.com", "a=b", "x - y", "1+1", "'=1+1",
            "SELECT 1", "{a:1}", "  indented", "   "})
    void textThatCannotOpenAsAFormulaIsWrittenAsItIs(String value) {
        assertThat(CsvCell.text(value).encoded()).isEqualTo(value);
    }

    @ParameterizedTest
    @ValueSource(strings = {"=1+1", "+1+1", "-1+1", "@SUM(1+1)", "=cmd|' /C calc'!A0",
            "-- a comment", "-", "+", "--", "- 5", "-5%", "-$5", "-0x1F", "-Infinity", "=5",
            "+1 555 0100", "@alice", " =1+1", "   -1+1"})
    void textThatCouldOpenAsAFormulaGetsASingleQuoteInFront(String value) {
        assertThat(CsvCell.text(value).encoded()).isEqualTo("'" + value);
    }

    /** Full-width and small forms of the four characters, which some locales read as the same. */
    @ParameterizedTest
    @ValueSource(ints = {0xFF1D, 0xFF0B, 0xFF0D, 0xFF20, 0xFE66, 0xFE62, 0xFE63, 0xFE6B})
    void aCompatibilityFormOfALeadCountsToo(int codePoint) {
        var lead = Character.toString(codePoint);

        assertThat(CsvCell.text(lead + "1+1").encoded()).isEqualTo("'" + lead + "1+1");
    }

    /** A dash that only looks like a minus starts ordinary prose and is not one of the four. */
    @Test
    void aTypographicDashIsNotALead() {
        assertThat(CsvCell.text(EM_DASH + " said he").encoded()).isEqualTo(EM_DASH + " said he");
        assertThat(CsvCell.text(MINUS_SIGN + "5").encoded()).isEqualTo(MINUS_SIGN + "5");
    }

    /** A reader may drop what comes before the lead, so it is skipped when looking for one. */
    @ParameterizedTest
    @MethodSource("invisiblePrefixes")
    void aLeadBehindCharactersAReaderMayDropCountsToo(String prefix) {
        assertThat(CsvCell.text(prefix + "=1+1").encoded()).isEqualTo("'" + prefix + "=1+1");
        assertThat(CsvCell.text(prefix + "plain").encoded()).isEqualTo(prefix + "plain");
    }

    static Stream<String> invisiblePrefixes() {
        return Stream.of(" ", NO_BREAK_SPACE, ZERO_WIDTH_SPACE, NUL, LANGUAGE_TAG,
                " " + NO_BREAK_SPACE + " ");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\tplain", "\rplain", "\nplain", "\t"})
    void aCellThatBeginsWithATabOrLineEndGetsASingleQuoteWhateverFollows(String value) {
        assertThat(CsvCell.text(value).encoded()).isEqualTo("\"'" + value + "\"");
    }

    /** One quote for the cell, and one where a reader that splits there would start the next. */
    @ParameterizedTest
    @ValueSource(strings = {"\t", "\r", "\n"})
    void aLeadBehindALeadingTabOrLineEndGetsItsOwnSingleQuote(String start) {
        assertThat(CsvCell.text(start + "=1+1").encoded())
                .isEqualTo("\"'" + start + "'=1+1\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"-5", "+5", "-12.50", "+15550100", "-.5", "-5.", "-1e3", "+1E-3",
            "-0", "-123456789012345678901234567890"})
    void aCellThatIsOnlyANumberIsLeftAlone(String value) {
        assertThat(CsvCell.text(value).encoded()).isEqualTo(value);
    }

    @ParameterizedTest
    @ValueSource(strings = {"-5+3", "-5 ", " -5", "-1.2.3", "-e3", "-5e", "+-5", "-5-", "-.",
            "-1e3e3"})
    void aSignedCellThatIsNotOnlyANumberGetsASingleQuote(String value) {
        assertThat(CsvCell.text(value).encoded()).isEqualTo("'" + value);
    }

    @Test
    void aCellIsQuotedWhenAReaderWouldOtherwiseSplitIt() {
        assertThat(CsvCell.text("a,b").encoded()).isEqualTo("\"a,b\"");
        assertThat(CsvCell.text("say \"hi\"").encoded()).isEqualTo("\"say \"\"hi\"\"\"");
        assertThat(CsvCell.text("line1\nline2").encoded()).isEqualTo("\"line1\nline2\"");
        assertThat(CsvCell.text("cr\rhere").encoded()).isEqualTo("\"cr\rhere\"");
        assertThat(CsvCell.text("a;b").encoded()).isEqualTo("\"a;b\"");
        assertThat(CsvCell.text("a\tb").encoded()).isEqualTo("\"a\tb\"");
        assertThat(CsvCell.verbatim("a,b;c").encoded()).isEqualTo("\"a,b;c\"");
    }

    /**
     * A reader that separates on ';' or tabs alone cuts the cell there whatever the quoting, and
     * at the line ends inside it, so each part is checked like the start of a cell.
     */
    @Test
    void aLeadBehindASemicolonTabOrLineEndGetsASingleQuoteToo() {
        assertThat(CsvCell.text("a;=1+1").encoded()).isEqualTo("\"a;'=1+1\"");
        assertThat(CsvCell.text("a\t=1+1").encoded()).isEqualTo("\"a\t'=1+1\"");
        assertThat(CsvCell.text("a\n=1+1").encoded()).isEqualTo("\"a\n'=1+1\"");
        assertThat(CsvCell.text("a\r\n=1+1;b").encoded()).isEqualTo("\"a\r\n'=1+1;b\"");
        assertThat(CsvCell.text("a; =1+1").encoded()).isEqualTo("\"a;' =1+1\"");
        assertThat(CsvCell.text("a;\"=1+1").encoded()).isEqualTo("\"a;'\"\"=1+1\"");
        assertThat(CsvCell.text("x;=1+1;y;-1+1").encoded()).isEqualTo("\"x;'=1+1;y;'-1+1\"");
        // Only a whole cell may pass as a number: a part runs on into the rest of the record.
        assertThat(CsvCell.text("a;-5;+7").encoded()).isEqualTo("\"a;'-5;'+7\"");
        assertThat(CsvCell.text("-- one\n-- two").encoded()).isEqualTo("\"'-- one\n'-- two\"");
    }

    @Test
    void aPartThatCannotOpenAsAFormulaIsLeftAlone() {
        assertThat(CsvCell.text("a;b").encoded()).isEqualTo("\"a;b\"");
        assertThat(CsvCell.text("a; b\nc").encoded()).isEqualTo("\"a; b\nc\"");
        assertThat(CsvCell.text("a;5;7.5;b").encoded()).isEqualTo("\"a;5;7.5;b\"");
        assertThat(CsvCell.text("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7)").encoded())
                .isEqualTo("\"Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7)\"");
        assertThat(CsvCell.text("BEGIN; DELETE FROM t; COMMIT;").encoded())
                .isEqualTo("\"BEGIN; DELETE FROM t; COMMIT;\"");
    }

    /**
     * The same row read three ways: by a reader that separates on commas, on ';' and on tabs. None
     * of them may get a cell that opens as a formula.
     */
    @ParameterizedTest
    @ValueSource(strings = {"=1+1", "x;=1+1;y", "x; =1+1;y", "x;\"=1+1;y", "x;\"\"=1+1", "x;\";=1+1",
            "x;\t=1+1", "x\t=1+1\ty", "\t=1+1\ty", "x\n=1+1", "x\r\n=1+1;y", "x\r=1+1", ";=1+1",
            "=1+1;", "x;", "\"=1+1", "a;-5;b", "x;+7", "x;@SUM(1+1)", "x;+1+1;-1+1",
            "SELECT 1 /*\n=cmd|' /C calc'!A0\n*/", "- a\n- b\n- c", "x;\n;=1+1", "x,=1+1",
            "Mozilla/5.0 (X11; Linux x86_64);=7+7;z", "listInvoices;=8+8;legacyExport"})
    void noReaderGetsACellThatOpensAsAFormula(String value) {
        var row = CsvCell.row(CsvCell.verbatim("id"), CsvCell.text(value),
                CsvCell.verbatim("0102fe"));

        for (char separator : new char[] {',', ';', '\t'}) {
            assertThat(CsvTestSupport.recordsAsReadWith(separator, row))
                    .as("read with separator U+%04X", (int) separator)
                    .allSatisfy(record -> assertThat(record)
                            .noneMatch(CsvCellTest::opensAsAFormula));
        }
    }

    /** What a spreadsheet does: drop leading blanks, then look at the first character. */
    private static boolean opensAsAFormula(String cell) {
        var visible = cell.strip();
        return !visible.isEmpty() && "=+-@".indexOf(visible.charAt(0)) >= 0
                && !PLAIN_NUMBER.matcher(visible).matches();
    }

    /**
     * The two examples the OWASP CSV injection page gives for this sanitisation. The first comes
     * out with one quote more than there, behind the ';'.
     */
    @Test
    void theSingleQuoteGoesInBeforeTheQuoting() {
        assertThat(CsvCell.text("=1+2\";=1+2").encoded()).isEqualTo("\"'=1+2\"\";'=1+2\"");
        assertThat(CsvCell.text("=1+2'\" ;,=1+2").encoded())
                .isEqualTo("\"'=1+2'\"\" ;,=1+2\"");
    }

    @Test
    void verbatimNeverAddsASingleQuote() {
        assertThat(CsvCell.verbatim("query_request_id").encoded()).isEqualTo("query_request_id");
        assertThat(CsvCell.verbatim("-Infinity").encoded()).isEqualTo("-Infinity");
        assertThat(CsvCell.verbatim("0102fe").encoded()).isEqualTo("0102fe");
    }

    @Test
    void aValueTheApplicationProducedIsWrittenAsItIs() {
        var id = UUID.fromString("11111111-1111-1111-1111-111111111111");

        assertThat(CsvCell.of(-42).encoded()).isEqualTo("-42");
        assertThat(CsvCell.of(-12.5).encoded()).isEqualTo("-12.5");
        assertThat(CsvCell.of(-7L).encoded()).isEqualTo("-7");
        assertThat(CsvCell.of(new BigDecimal("-0.50")).encoded()).isEqualTo("-0.50");
        assertThat(CsvCell.of(true).encoded()).isEqualTo("true");
        assertThat(CsvCell.of(id).encoded()).isEqualTo(id.toString());
        assertThat(CsvCell.of(Instant.parse("2026-05-01T10:00:00Z")).encoded())
                .isEqualTo("2026-05-01T10:00:00Z");
        assertThat(CsvCell.of(LocalDate.of(2026, 6, 22)).encoded()).isEqualTo("2026-06-22");
        assertThat(CsvCell.of(QueryType.SELECT).encoded()).isEqualTo("SELECT");
    }

    @Test
    void anAbsentTypedValueIsAnEmptyCell() {
        assertThat(CsvCell.of((Number) null).encoded()).isEmpty();
        assertThat(CsvCell.of((Boolean) null).encoded()).isEmpty();
        assertThat(CsvCell.of((UUID) null).encoded()).isEmpty();
        assertThat(CsvCell.of((Instant) null).encoded()).isEmpty();
        assertThat(CsvCell.of((QueryType) null).encoded()).isEmpty();
    }

    @Test
    void aRowIsItsCellsSeparatedByCommasAndEndedByCrlf() {
        assertThat(CsvCell.row(CsvCell.of(1), CsvCell.text("=x"), CsvCell.text(null),
                CsvCell.text("a,b"))).isEqualTo("1,'=x,,\"a,b\"\r\n");
        assertThat(CsvCell.row(List.of(CsvCell.verbatim("only")))).isEqualTo("only\r\n");
        assertThat(CsvCell.row()).isEqualTo("\r\n");
    }

    @Test
    void aVerbatimRowIsAHeaderTheApplicationDefines() {
        assertThat(CsvCell.verbatimRow("id", "created_at", "name")).isEqualTo("id,created_at,name\r\n");
    }

    @Test
    void aCellPrintsAsItIsEncoded() {
        assertThat(CsvCell.text("a,b")).hasToString("\"a,b\"");
    }
}
