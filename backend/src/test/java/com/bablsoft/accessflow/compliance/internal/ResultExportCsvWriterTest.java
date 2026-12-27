package com.bablsoft.accessflow.compliance.internal;

import com.bablsoft.accessflow.CsvTestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

class ResultExportCsvWriterTest {

    private final ResultExportCsvWriter writer = new ResultExportCsvWriter();

    private String write(List<String> columns, List<List<Object>> rows, String header,
                         String footer) {
        return new String(writer.write(columns, rows, header, footer), UTF_8);
    }

    @Test
    void writesHeaderRowAndDataRowsWithCrlf() {
        var csv = write(List.of("id", "name"),
                List.of(List.of(1, "alice"), List.of(2, "bob")), null, null);

        assertThat(csv).isEqualTo("id,name\r\n1,alice\r\n2,bob\r\n");
    }

    @Test
    void escapesCommaQuoteAndNewline() {
        var csv = write(List.of("v"), List.of(
                List.of("a,b"),
                List.of("say \"hi\""),
                List.of("line1\nline2"),
                List.of("cr\rhere")), null, null);

        assertThat(csv).isEqualTo("v\r\n"
                + "\"a,b\"\r\n"
                + "\"say \"\"hi\"\"\"\r\n"
                + "\"line1\nline2\"\r\n"
                + "\"cr\rhere\"\r\n");
    }

    @Test
    void nullCellsRenderEmpty() {
        var row = new ArrayList<Object>(Arrays.asList(1, null));
        var csv = write(List.of("id", "name"), List.of(row), null, null);

        assertThat(csv).isEqualTo("id,name\r\n1,\r\n");
    }

    @Test
    void watermarkHeaderAndFooterAreSingleCellFirstAndLastRecords() {
        var csv = write(List.of("id"), List.of(List.of(1)),
                "AccessFlow export | a@x.com", "AccessFlow export end | 1 rows");

        assertThat(csv).isEqualTo("AccessFlow export | a@x.com\r\n"
                + "id\r\n"
                + "1\r\n"
                + "AccessFlow export end | 1 rows\r\n");
    }

    @Test
    void watermarkContainingCommaIsQuotedAsOneCell() {
        var csv = write(List.of("id"), List.of(),
                "exported, watch out", null);

        assertThat(csv).startsWith("\"exported, watch out\"\r\nid\r\n");
    }

    @Test
    void noWatermarkMeansNoExtraRecords() {
        var csv = write(List.of("id"), List.of(List.of(7)), null, null);

        assertThat(csv).isEqualTo("id\r\n7\r\n");
        assertThat(csv).doesNotContain("AccessFlow export");
    }

    @ParameterizedTest
    @MethodSource(CsvTestSupport.FORMULA_LEADS)
    void aTextCellOrColumnNameCannotOpenAsAFormula(String lead) {
        var csv = write(List.of("id", lead + "alias"),
                List.of(List.of(1, lead + "cmd|' /C calc'!A0")), null, null);

        var records = CsvTestSupport.records(csv);

        assertThat(records.get(0)).containsExactly("id", "'" + lead + "alias");
        assertThat(records.get(1)).containsExactly("1", "'" + lead + "cmd|' /C calc'!A0");
    }

    @Test
    void aNegativeNumberStaysANumber() {
        var csv = write(List.of("int", "float", "decimal"),
                List.of(List.of(-42, -12.5, new BigDecimal("-0.50"))), null, null);

        assertThat(csv).isEqualTo("int,float,decimal\r\n-42,-12.5,-0.50\r\n");
    }

    @Test
    void aBooleanCellIsWrittenAsItIs() {
        var csv = write(List.of("active"), List.of(List.of(true), List.of(false)), null, null);

        assertThat(csv).isEqualTo("active\r\ntrue\r\nfalse\r\n");
    }

    /** Some engines hand numbers over as text; a cell that is only a number is still one. */
    @Test
    void aTextCellThatIsOnlyANumberIsLeftAlone() {
        var csv = write(List.of("v"),
                List.of(List.of("-12.50"), List.of("+7"), List.of("-1e3"), List.of("-.5")), null,
                null);

        assertThat(csv).isEqualTo("v\r\n-12.50\r\n+7\r\n-1e3\r\n-.5\r\n");
    }

    /** A reader that separates on ';' or tabs would start a cell at the '='. */
    @Test
    void aPartAnotherReaderWouldSplitOffCannotOpenAsAFormula() {
        var csv = write(List.of("v"), List.of(List.of("a;=1+1"), List.of("a\t=1+1")), null, null);

        assertThat(csv).isEqualTo("v\r\n\"a;'=1+1\"\r\n\"a\t'=1+1\"\r\n");
    }

    @Test
    void emptyRowsProduceHeaderOnly() {
        var csv = write(List.of("a", "b"), List.of(), null, null);

        assertThat(csv).isEqualTo("a,b\r\n");
    }
}
