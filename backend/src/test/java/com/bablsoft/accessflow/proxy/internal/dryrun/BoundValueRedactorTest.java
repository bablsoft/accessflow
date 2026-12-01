package com.bablsoft.accessflow.proxy.internal.dryrun;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static com.bablsoft.accessflow.proxy.internal.dryrun.BoundValueRedactor.MARKER;
import static org.assertj.core.api.Assertions.assertThat;

class BoundValueRedactorTest {

    private static BoundValueRedactor redactor(Object... values) {
        return redactor(ValueConversions.NONE, values);
    }

    private static BoundValueRedactor redactor(ValueConversions conversions, Object... values) {
        return BoundValueRedactor.forValues(List.of(values), conversions).orElseThrow();
    }

    /** A JSON-style unicode escape, built so no escape sequence sits in this source file. */
    private static String unicodeEscape(int code) {
        return "\\" + String.format("u%04x", code);
    }

    @Nested
    class PostgreSql {

        @Test
        void masksACastTextLiteral() {
            var masked = redactor("customer-1234@acme.example")
                    .redact("((email)::text = 'customer-1234@acme.example'::text)");

            assertThat(masked).isEqualTo("((email)::text = '" + MARKER + "'::text)");
        }

        @Test
        void masksADoubledQuote() {
            var masked = redactor("o'brien@acme.example")
                    .redact("((email)::text = 'o''brien@acme.example'::text)");

            assertThat(masked).isEqualTo("((email)::text = '" + MARKER + "'::text)");
        }

        @Test
        void masksEveryElementOfAnArrayLiteral() {
            var masked = redactor("eng", "ops \"core\"")
                    .redact("((team)::text = ANY ('{eng,\"ops \\\"core\\\"\"}'::text[]))");

            assertThat(masked).isEqualTo(
                    "((team)::text = ANY ('{" + MARKER + ",\"" + MARKER + "\"}'::text[]))");
        }

        @Test
        void masksAStandardConformingBackslash() {
            var masked = redactor("dom\\user").redact("((login)::text = 'dom\\user'::text)");

            assertThat(masked).isEqualTo("((login)::text = '" + MARKER + "'::text)");
        }

        @Test
        void masksTheRawJsonPlanAndKeepsItsFigures() {
            var raw = """
                    [{"Plan": {"Node Type": "Index Scan", "Plan Rows": 7, \
                    "Index Cond": "((email)::text = 'o''brien@acme.example'::text)", \
                    "Filter": "((note)::text = 'say \\"hi\\"'::text)"}}]""";

            var masked = redactor("o'brien@acme.example", "say \"hi\"").redactRaw(raw);

            assertThat(masked)
                    .contains("\"Index Cond\": \"((email)::text = '" + MARKER + "'::text)\"")
                    .contains("\"Filter\": \"((note)::text = '" + MARKER + "'::text)\"")
                    .contains("\"Plan Rows\": 7")
                    .doesNotContain("brien").doesNotContain("hi");
        }
    }

    @Nested
    class MySql {

        @Test
        void masksABackslashEscapedQuote() {
            var masked = redactor("o'brien@acme.example")
                    .redact("(`db`.`users`.`email` = 'o\\'brien@acme.example')");

            assertThat(masked).isEqualTo("(`db`.`users`.`email` = '" + MARKER + "')");
        }

        @Test
        void masksACharsetIntroducedLiteral() {
            var masked = redactor("dana@acme.example")
                    .redact("(`db`.`users`.`email` = _utf8mb4'dana@acme.example')");

            assertThat(masked).isEqualTo("(`db`.`users`.`email` = _utf8mb4'" + MARKER + "')");
        }

        @Test
        void masksTheEscapeEscapedAgainInTheRawJson() {
            var raw = "{\"query_block\": {\"table\": {\"table_name\": \"users\", "
                    + "\"attached_condition\": \"(`users`.`email` = 'o\\\\'brien@acme.example')\", "
                    + "\"rows_examined_per_scan\": 3}}}";

            var masked = redactor("o'brien@acme.example").redactRaw(raw);

            assertThat(masked)
                    .contains("\"attached_condition\": \"(`users`.`email` = '" + MARKER + "')\"")
                    .contains("\"rows_examined_per_scan\": 3")
                    .doesNotContain("brien");
        }

        @Test
        void masksAStringTheServerConvertedIntoANumber() {
            var masked = redactor(ValueConversions.MYSQL, "042")
                    .redact("(`db`.`t`.`tenant` = 42)");

            assertThat(masked).isEqualTo("(`db`.`t`.`tenant` = " + MARKER + ")");
        }

        @Test
        void refusesATemporalLiteralTheValueWasConvertedInto() {
            var redactor = redactor(ValueConversions.MYSQL, "20240101");

            assertThat(redactor.redact("(`db`.`t`.`created` = DATE'2024-01-01')")).isNull();
            assertThat(redactor.redactRaw(
                    "{\"attached_condition\": \"(`t`.`created` = DATE'2024-01-01')\"}")).isNull();
        }

        @Test
        void keepsATemporalLiteralHoldingOnlyTheMarker() {
            var masked = redactor(ValueConversions.MYSQL, "2024-01-01")
                    .redact("(`db`.`t`.`created` = DATE'2024-01-01')");

            assertThat(masked).isEqualTo("(`db`.`t`.`created` = DATE'" + MARKER + "')");
        }

        @Test
        void refusesATemporalLiteralWithAnythingBesidesTheMarker() {
            assertThat(redactor(ValueConversions.MYSQL, "2024-01-01")
                    .redact("(`db`.`t`.`created` = TIMESTAMP'2024-01-01 00:00:00')")).isNull();
        }

        @Test
        void refusesATemporalLiteralVouchedForOnlyByNumbersOfAnotherValue() {
            // Masking 01 by value inside the date must not make the date look masked.
            assertThat(redactor(ValueConversions.MYSQL, "01", "20240101")
                    .redact("(`t`.`tier` = 01) and (`t`.`d` = DATE'2024-01-01')")).isNull();
            assertThat(redactor(ValueConversions.MYSQL, "1", "20240101")
                    .redact("(`t`.`tier` = 1) and (`t`.`d` = DATE'2024-01-01')")).isNull();
        }

        @Test
        void masksATwoDigitValueTheServerConvertedIntoAYear() {
            assertThat(redactor(ValueConversions.MYSQL, "24").redact("(`m`.`y` = 2024)"))
                    .isEqualTo("(`m`.`y` = " + MARKER + ")");
            assertThat(redactor(ValueConversions.MYSQL, "75").redact("m.y = 1975"))
                    .isEqualTo("m.y = " + MARKER);
            // Without the MySQL conversions a year is just another number.
            assertThat(redactor("24").redact("(`m`.`y` = 2024)")).isEqualTo("(`m`.`y` = 2024)");
        }
    }

    @Nested
    class MongoDb {

        @Test
        void masksAStageFilter() {
            var masked = redactor("sales").redact("filter: {\"team\": {\"$eq\": \"sales\"}}");

            assertThat(masked).isEqualTo("filter: {\"team\": {\"$eq\": \"" + MARKER + "\"}}");
        }

        @Test
        void masksAnEscapedQuoteInExtendedJson() {
            var masked = redactor("say \"hi\"")
                    .redact("filter: {\"note\": {\"$eq\": \"say \\\"hi\\\"\"}}");

            assertThat(masked).isEqualTo("filter: {\"note\": {\"$eq\": \"" + MARKER + "\"}}");
        }

        @Test
        void masksIndexBoundsEscapedTwice() {
            var raw = "{\"queryPlanner\": {\"winningPlan\": {\"stage\": \"IXSCAN\", "
                    + "\"indexBounds\": {\"note\": [\"[\\\"say \\\\\\\"hi\\\\\\\"\\\", "
                    + "\\\"say \\\\\\\"hi\\\\\\\"\\\"]\"]}}}}";

            var masked = redactor("say \"hi\"").redactRaw(raw);

            assertThat(masked).contains("[\\\"" + MARKER + "\\\", \\\"" + MARKER + "\\\"]")
                    .doesNotContain("say").doesNotContain("hi");
        }

    }

    @Nested
    class CouchbaseAndNeo4j {

        @Test
        void keepsAParameterName() {
            var redactor = redactor("sales");

            assertThat(redactor.redact("((`u`.`team`) = $af_rls_0)"))
                    .isEqualTo("((`u`.`team`) = $af_rls_0)");
            assertThat(redactor.redact("n.team = $af_rls_0")).isEqualTo("n.team = $af_rls_0");
        }

        @Test
        void masksAQuotedSpanInAMapRenderedPlan() {
            var raw = "{plan={#operator=Sequence, ~children=[{#operator=IndexScan3, "
                    + "spans=[{range=[{low=\"sales\", high=\"sales\", inclusion=3}]}]}]}}";

            assertThat(redactor("sales").redactRaw(raw))
                    .contains("low=\"" + MARKER + "\", high=\"" + MARKER + "\"");
        }

        @Test
        void refusesAnUnquotedValueOutsideAString() {
            var raw = "{plan={#operator=Filter, condition=team = sales}}";

            assertThat(redactor("sales").redactRaw(raw)).isNull();
        }
    }

    @Nested
    class Matching {

        @Test
        void ignoresLetterCase() {
            assertThat(redactor("Acme").redact("(t.c = 'ACME')"))
                    .isEqualTo("(t.c = '" + MARKER + "')");
        }

        @Test
        void masksUnicodeEscapedCharacters() {
            var cafe = "caf" + (char) 0xE9;
            var raw = "{\"filter\": \"caf" + unicodeEscape(0xE9) + "\", \"q\": \"o"
                    + unicodeEscape('\'') + "brien\"}";

            var masked = redactor(cafe, "o'brien").redactRaw(raw);

            assertThat(masked).isEqualTo(
                    "{\"filter\": \"" + MARKER + "\", \"q\": \"" + MARKER + "\"}");
        }

        @Test
        void masksAnEscapedNewline() {
            assertThat(redactor("line1\nline2").redactRaw("{\"f\": \"line1\\nline2\"}"))
                    .isEqualTo("{\"f\": \"" + MARKER + "\"}");
        }

        @Test
        void leavesTheEscapeOfTheNextCharacterAfterATrailingBackslash() {
            assertThat(redactor("dom\\").redactRaw("{\"f\": \"dom\\\\\\\"x\"}"))
                    .isEqualTo("{\"f\": \"" + MARKER + "\\\"x\"}");
        }

        @Test
        void neverTouchesALongerNumber() {
            assertThat(redactor("42").redact("(t.qty > 4200)")).isEqualTo("(t.qty > 4200)");
        }

        @Test
        void masksAValueGluedToAnUnderscore() {
            assertThat(redactor("acme").redact("(t.c = 'acme_corp')"))
                    .isEqualTo("(t.c = '" + MARKER + "_corp')");
        }

        @Test
        void prefersTheLongerValue() {
            assertThat(redactor("acme", "acme corp").redact("(t.c = 'acme corp')"))
                    .isEqualTo("(t.c = '" + MARKER + "')");
        }

        @Test
        void neverRescansTheMarker() {
            assertThat(redactor("acme", "row").redact("(a = 'acme') AND (b = 'row')"))
                    .isEqualTo("(a = '" + MARKER + "') AND (b = '" + MARKER + "')");
        }

        @Test
        void masksIntegralNumbersAndUuids() {
            var id = UUID.fromString("3f2a1b7c-0d4e-4f5a-8b6c-7d8e9f0a1b2c");

            assertThat(redactor(5, 7L, BigInteger.TEN, id)
                    .redact("(tier = 5) AND (rank = 7) AND (n = 10) AND (id = '" + id + "'::uuid)"))
                    .isEqualTo("(tier = " + MARKER + ") AND (rank = " + MARKER + ") AND (n = "
                            + MARKER + ") AND (id = '" + MARKER + "'::uuid)");
        }

        @Test
        void masksANegativeNumber() {
            assertThat(redactor("-7").redact("(t.x = -7)")).isEqualTo("(t.x = " + MARKER + ")");
        }

        @Test
        void masksAPlainTextPlan() {
            assertThat(redactor("acme").redactRaw("Filter (tenant#12 = acme)"))
                    .isEqualTo("Filter (tenant#12 = " + MARKER + ")");
        }

        @Test
        void passesNullThrough() {
            assertThat(redactor("acme").redact(null)).isNull();
            assertThat(redactor("acme").redactRaw(null)).isNull();
        }
    }

    @Nested
    class FailClosed {

        @Test
        void refusesAValueTheEngineSplitIntoWords() {
            assertThat(redactor("dana@acme.example").redact("email:dana email:acme.example"))
                    .isNull();
        }

        @Test
        void refusesARawPlanWhoseFigureEqualsANumericValue() {
            var raw = "[{\"Plan\": {\"Plan Rows\": 42, \"Filter\": \"(t = '42'::text)\"}}]";

            assertThat(redactor("42").redactRaw(raw)).isNull();
        }

        @Test
        void masksOnlyInsideStringsSoAFigureIsNeverRewritten() {
            var raw = "[{\"Plan\": {\"Plan Rows\": 7, \"Filter\": \"(t = '42'::text)\"}}]";

            assertThat(redactor("42").redactRaw(raw)).isEqualTo(
                    "[{\"Plan\": {\"Plan Rows\": 7, \"Filter\": \"(t = '" + MARKER + "'::text)\"}}]");
        }

        @Test
        void refusesAValueHiddenByAUnicodeEscape() {
            assertThat(redactor("acme").redact("(c = 'acm" + unicodeEscape('e') + "')")).isNull();
        }

        @Test
        void refusesAValueHiddenByUtf8ByteEscapes() {
            var cafe = "caf" + (char) 0xE9;

            assertThat(redactor(cafe).redact("(c = _latin1'caf\\xC3\\xA9')")).isNull();
            assertThat(redactor("acme").redact("(c = 'ac\\x6de')")).isNull();
        }

        @Test
        void refusesAValueGluedToAnEscapedNewline() {
            assertThat(redactor("acme").redact("(c = 'x\\nacme')")).isNull();
        }

        @Test
        void cannotMaskAValueOfAnotherType() {
            assertThat(BoundValueRedactor.forValues(List.of(true), ValueConversions.NONE)).isEmpty();
            assertThat(BoundValueRedactor.forValues(List.of(1.5d), ValueConversions.NONE)).isEmpty();
            assertThat(BoundValueRedactor.forValues(List.of(LocalDate.of(2024, 1, 1)),
                    ValueConversions.NONE))
                    .isEmpty();
            assertThat(BoundValueRedactor.forValues(Arrays.asList("acme", null),
                    ValueConversions.NONE)).isEmpty();
        }

        @Test
        void cannotMaskAValueWithoutALetterOrDigit() {
            assertThat(BoundValueRedactor.forValues(List.of("  "), ValueConversions.NONE)).isEmpty();
            assertThat(BoundValueRedactor.forValues(List.of("--"), ValueConversions.NONE)).isEmpty();
            assertThat(BoundValueRedactor.forValues(List.of(""), ValueConversions.NONE)).isEmpty();
        }

        @Test
        void checksShortWordsOnlyWhenTheValueHasNoLongerOne() {
            assertThat(redactor("a-1").redact("(x = 'b') AND (y = 1)")).isNull();
            assertThat(redactor("a-bc").redact("(x = 'a')")).isEqualTo("(x = 'a')");
        }

        @Test
        void changesNothingWithoutValues() {
            var none = BoundValueRedactor.forValues(List.of(), ValueConversions.MYSQL)
                    .orElseThrow();

            assertThat(none.redact("(d = DATE'2024-01-01')")).isEqualTo("(d = DATE'2024-01-01')");
            assertThat(none.redactRaw("{\"a\": 1}")).isEqualTo("{\"a\": 1}");
        }
    }
}
