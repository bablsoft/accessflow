package com.bablsoft.accessflow.core.api;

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
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class CsvCellTest {

    private static final String FULLWIDTH_EQUALS = Character.toString(0xFF1D);
    private static final String FULLWIDTH_PLUS = Character.toString(0xFF0B);
    private static final String FULLWIDTH_MINUS = Character.toString(0xFF0D);
    private static final String FULLWIDTH_AT = Character.toString(0xFF20);
    private static final String NO_BREAK_SPACE = Character.toString(0x00A0);
    private static final String ZERO_WIDTH_SPACE = Character.toString(0x200B);
    private static final String NUL = Character.toString(0x0000);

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

    @ParameterizedTest
    @MethodSource("fullWidthLeads")
    void theFullWidthFormOfALeadCountsToo(String lead) {
        assertThat(CsvCell.text(lead + "1+1").encoded()).isEqualTo("'" + lead + "1+1");
    }

    static Stream<String> fullWidthLeads() {
        return Stream.of(FULLWIDTH_EQUALS, FULLWIDTH_PLUS, FULLWIDTH_MINUS, FULLWIDTH_AT);
    }

    /** A reader may drop what comes before the lead, so it is skipped when looking for one. */
    @ParameterizedTest
    @MethodSource("invisiblePrefixes")
    void aLeadBehindCharactersAReaderMayDropCountsToo(String prefix) {
        assertThat(CsvCell.text(prefix + "=1+1").encoded()).isEqualTo("'" + prefix + "=1+1");
        assertThat(CsvCell.text(prefix + "plain").encoded()).isEqualTo(prefix + "plain");
    }

    static Stream<String> invisiblePrefixes() {
        return Stream.of(" ", NO_BREAK_SPACE, ZERO_WIDTH_SPACE, NUL, " " + NO_BREAK_SPACE + " ");
    }

    /** Quoted as well, so a reader that separates on tabs or line ends cannot split the cell. */
    @ParameterizedTest
    @ValueSource(strings = {"\t=1+1", "\r=1+1", "\n=1+1", "\tplain", "\rplain", "\nplain", "\t"})
    void aCellThatBeginsWithATabOrLineEndGetsASingleQuoteAndIsQuoted(String value) {
        assertThat(CsvCell.text(value).encoded()).isEqualTo("\"'" + value + "\"");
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

    /** Without the quotes a reader that separates on ';' or tab would start a cell at the '='. */
    @Test
    void aLeadBehindAnotherReadersSeparatorStaysInsideOneQuotedCell() {
        assertThat(CsvCell.text("a;=1+1").encoded()).isEqualTo("\"a;=1+1\"");
        assertThat(CsvCell.text("a\t=1+1").encoded()).isEqualTo("\"a\t=1+1\"");
    }

    /** The two examples the OWASP CSV injection page gives for this sanitisation. */
    @Test
    void theSingleQuoteGoesInBeforeTheQuoting() {
        assertThat(CsvCell.text("=1+2\";=1+2").encoded()).isEqualTo("\"'=1+2\"\";=1+2\"");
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
